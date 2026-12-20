package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class ReviewService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final GroupService groups;
    private final ProjectRepository projects;
    private final TaskRepository tasks;
    private final EvidenceRepository evidences;
    private final ReviewRepository reviews;
    private final TaskStatusService statusService;
    private final AuditRecorder audit;

    public ReviewService(GroupService groups, ProjectRepository projects, TaskRepository tasks,
                         EvidenceRepository evidences, ReviewRepository reviews,
                         TaskStatusService statusService, AuditRecorder audit) {
        this.groups = groups;
        this.projects = projects;
        this.tasks = tasks;
        this.evidences = evidences;
        this.reviews = reviews;
        this.statusService = statusService;
        this.audit = audit;
    }

    public record SubmitCommand(long evidenceId, long taskRowVersion, String note) {}
    public record DecisionCommand(long evidenceId, long taskRowVersion, boolean approved,
                                  String comment, Integer qualityScore) {}
    public record ReopenCommand(long taskRowVersion, String reason) {}
    public record ReviewOutcome(TaskStatusService.Detail detail, List<Evidence> evidences,
                                List<ReviewRecord> reviews) {}

    public List<ReviewRecord> history(AccountProfile actor, long projectId, long teamId, long taskId) {
        groups.visibleTeam(actor, projectId, teamId);
        tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        return reviews.listByTask(taskId);
    }

    @Transactional
    public ReviewOutcome submit(AccountProfile actor, long projectId, long teamId, long taskId,
                                SubmitCommand input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!EvidenceService.canSubmitterWrite(actor, team, task)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.rowVersion() != input.taskRowVersion()) throw conflict();
        if (task.status() != TaskStatus.IN_PROGRESS) {
            throw new CollaborationException(Code.CONFLICT, "仅进行中的任务可提交成果审核");
        }
        var evidence = evidences.find(taskId, input.evidenceId())
                .orElseThrow(() -> new CollaborationException(Code.INVALID_INPUT, "所选成果版本不存在"));
        if (evidence.status() != Evidence.Status.DRAFT) {
            throw new CollaborationException(Code.CONFLICT, "仅待提交草稿版本可发起提交，请先上传新版本");
        }
        String note = optional(input.note(), 500, "提交说明");
        var now = now();
        if (!evidences.updateStatus(evidence.id(), taskId, Evidence.Status.DRAFT, Evidence.Status.SUBMITTED, now)) {
            throw conflict();
        }
        String reason = note.isEmpty() ? "提交成果 v" + evidence.versionNo() : "提交成果 v" + evidence.versionNo() + "：" + note;
        if (reason.length() > 255) reason = reason.substring(0, 255);
        long nextVersion = statusService.transitionByReview(task, TaskStatus.REVIEWING, actor.id(), reason, evidence.id());
        reviews.append(taskId, evidence.id(), evidence.versionNo(), ReviewRecord.Action.SUBMIT,
                actor.id(), note, null, nextVersion, now);
        projects.recordChange(actor.id(), "EVIDENCE_SUBMITTED", evidence.id(),
                "task=" + taskId + ", version=v" + evidence.versionNo());
        audit.record(projectId, teamId, "EVIDENCE", evidence.id(), "EVIDENCE_SUBMITTED", actor.id(),
                Map.of("taskId", taskId, "taskStatus", task.status().name()),
                Map.of("taskStatus", TaskStatus.REVIEWING.name(), "evidenceVersion", evidence.versionNo()), note);
        return outcome(actor, projectId, teamId, taskId);
    }

    @Transactional
    public ReviewOutcome decide(AccountProfile actor, long projectId, long teamId, long taskId,
                                DecisionCommand input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!isReviewer(actor, team)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.rowVersion() != input.taskRowVersion()) throw conflict();
        if (task.status() != TaskStatus.REVIEWING) {
            throw new CollaborationException(Code.CONFLICT, "当前任务不在待审核状态，请刷新核对");
        }
        var active = evidences.latestSubmitted(taskId)
                .orElseThrow(() -> new CollaborationException(Code.CONFLICT, "当前没有待审核的成果版本"));
        if (active.id() != input.evidenceId()) {
            throw new CollaborationException(Code.CONFLICT, "待审成果版本已变更，请重新读取最新成果后再审核");
        }
        // 严禁未授权自审：成果上传人或提交人不可自行审核该成果
        boolean isSubmitter = reviews.latestSubmitterId(active.id())
                .map(submitterId -> submitterId == actor.id())
                .orElse(false);
        if (active.submitterId() == actor.id() || isSubmitter) {
            throw new CollaborationException(Code.FORBIDDEN, "禁止未授权自审，成果上传人或提交人不可自行审核该成果");
        }
        var now = now();
        if (input.approved()) {
            if (input.qualityScore() != null) {
                check(input.qualityScore() >= 1 && input.qualityScore() <= 5, "成果质量分须为 1～5 的整数");
            }
            String comment = optional(input.comment(), 500, "审核意见");
            if (!evidences.updateStatus(active.id(), taskId, Evidence.Status.SUBMITTED, Evidence.Status.APPROVED, null)) {
                throw conflict();
            }
            String reason = comment.isEmpty() ? "审核通过 v" + active.versionNo() : "审核通过 v" + active.versionNo() + "：" + comment;
            if (reason.length() > 255) reason = reason.substring(0, 255);
            long nextVersion = statusService.transitionByReview(task, TaskStatus.DONE, actor.id(), reason, active.id());
            reviews.append(taskId, active.id(), active.versionNo(), ReviewRecord.Action.APPROVE,
                    actor.id(), comment, input.qualityScore(), nextVersion, now);
            projects.recordChange(actor.id(), "EVIDENCE_APPROVED", active.id(),
                    "task=" + taskId + ", version=v" + active.versionNo());
            audit.record(projectId, teamId, "EVIDENCE", active.id(), "EVIDENCE_APPROVED", actor.id(),
                    Map.of("taskId", taskId, "taskStatus", TaskStatus.REVIEWING.name()),
                    Map.of("taskStatus", TaskStatus.DONE.name(), "evidenceVersion", active.versionNo()), comment);
        } else {
            check(input.qualityScore() == null, "退回审核时不能填写质量分");
            String comment = required(input.comment(), 500, "退回原因");
            if (!evidences.updateStatus(active.id(), taskId, Evidence.Status.SUBMITTED, Evidence.Status.REJECTED, null)) {
                throw conflict();
            }
            String reason = "审核退回 v" + active.versionNo() + "：" + comment;
            if (reason.length() > 255) reason = reason.substring(0, 255);
            long nextVersion = statusService.transitionByReview(task, TaskStatus.IN_PROGRESS, actor.id(), reason, active.id());
            reviews.append(taskId, active.id(), active.versionNo(), ReviewRecord.Action.REJECT,
                    actor.id(), comment, null, nextVersion, now);
            projects.recordChange(actor.id(), "EVIDENCE_REJECTED", active.id(),
                    "task=" + taskId + ", version=v" + active.versionNo());
            audit.record(projectId, teamId, "EVIDENCE", active.id(), "EVIDENCE_REJECTED", actor.id(),
                    Map.of("taskId", taskId, "taskStatus", TaskStatus.REVIEWING.name()),
                    Map.of("taskStatus", TaskStatus.IN_PROGRESS.name(), "evidenceVersion", active.versionNo()), comment);
        }
        return outcome(actor, projectId, teamId, taskId);
    }

    @Transactional
    public ReviewOutcome reopen(AccountProfile actor, long projectId, long teamId, long taskId,
                                ReopenCommand input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        groups.visibleTeam(actor, projectId, teamId);
        if (actor.role() != UserAccount.Role.TEACHER) throw denied();
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.rowVersion() != input.taskRowVersion()) throw conflict();
        if (task.status() != TaskStatus.DONE) {
            throw new CollaborationException(Code.CONFLICT, "仅已完成任务可发起复核");
        }
        String reason = required(input.reason(), 255, "复核原因");
        var approved = evidences.listByTask(taskId).stream()
                .filter(e -> e.status() == Evidence.Status.APPROVED)
                .findFirst()
                .orElseThrow(() -> new CollaborationException(Code.CONFLICT, "未找到已通过的成果版本，无法发起复核"));
        var now = now();
        if (!evidences.updateStatus(approved.id(), taskId, Evidence.Status.APPROVED, Evidence.Status.SUBMITTED, null)) {
            throw conflict();
        }
        long nextVersion = statusService.transitionByReview(task, TaskStatus.REVIEWING, actor.id(), "复核：" + reason, approved.id());
        reviews.append(taskId, approved.id(), approved.versionNo(), ReviewRecord.Action.REOPEN,
                actor.id(), reason, null, nextVersion, now);
        projects.recordChange(actor.id(), "EVIDENCE_REOPENED", approved.id(),
                "task=" + taskId + ", version=v" + approved.versionNo());
        audit.record(projectId, teamId, "EVIDENCE", approved.id(), "EVIDENCE_REOPENED", actor.id(),
                Map.of("taskId", taskId, "taskStatus", TaskStatus.DONE.name()),
                Map.of("taskStatus", TaskStatus.REVIEWING.name(), "evidenceVersion", approved.versionNo()), reason);
        return outcome(actor, projectId, teamId, taskId);
    }

    private ReviewOutcome outcome(AccountProfile actor, long projectId, long teamId, long taskId) {
        return new ReviewOutcome(
                statusService.detail(actor, projectId, teamId, taskId),
                evidences.listByTask(taskId),
                reviews.listByTask(taskId));
    }

    private static boolean isReviewer(AccountProfile actor, Team team) {
        return actor.role() == UserAccount.Role.TEACHER || team.isLeader(actor.id());
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
