package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.application.reporting.AuditRecorder;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class WorkLogService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final GroupService groups;
    private final ProjectRepository projects;
    private final TaskRepository tasks;
    private final WorkLogRepository logs;
    private final AuditRecorder audit;

    public WorkLogService(GroupService groups, ProjectRepository projects,
                          TaskRepository tasks, WorkLogRepository logs, AuditRecorder audit) {
        this.groups = groups;
        this.projects = projects;
        this.tasks = tasks;
        this.logs = logs;
        this.audit = audit;
    }

    public record Command(String content, BigDecimal hoursSpent, String problems, String nextPlan,
                          Long expectedVersion, String requestKey) {}
    public record VerifyCommand(WorkLog.VerifyStatus status, String note, long expectedVersion) {}
    public record LogHistory(WorkLog log, List<WorkLog.Revision> revisions, List<WorkLog.Verification> verifications) {}

    public List<WorkLog> list(AccountProfile actor, long projectId, long teamId, long taskId) {
        groups.visibleTeam(actor, projectId, teamId);
        tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        return logs.listByTask(taskId);
    }

    public LogHistory history(AccountProfile actor, long projectId, long teamId, long taskId, long logId) {
        groups.visibleTeam(actor, projectId, teamId);
        tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        var log = logs.find(taskId, logId).orElseThrow(CollaborationException::denied);
        return new LogHistory(log, logs.revisions(logId), logs.verifications(logId));
    }

    @Transactional
    public WorkLog create(AccountProfile actor, long projectId, long teamId, long taskId, Command input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!canRecord(actor, team, task)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.status() == TaskStatus.CANCELLED) {
            throw new CollaborationException(Code.CONFLICT, "已取消任务不能新增工作记录");
        }
        var validated = validate(input);
        String key = required(input.requestKey(), 80, "提交请求号");
        check(key.matches("[A-Za-z0-9_-]+"), "提交请求号格式错误");
        String opaqueKey = digest(key);
        String hash = fingerprint(validated);
        var prior = logs.receipt(taskId, actor.id(), opaqueKey);
        if (prior.isPresent()) {
            if (!prior.get().hash().equals(hash)) {
                throw new CollaborationException(Code.CONFLICT, "该请求号已用于不同工作记录内容，请刷新核对");
            }
            return logs.find(taskId, prior.get().workLogId()).orElseThrow();
        }
        var now = now();
        long id = logs.create(taskId, actor.id(), validated.content, validated.hours,
                validated.problems, validated.nextPlan, opaqueKey, hash, now);
        projects.recordChange(actor.id(), "WORK_LOG_CREATED", id, "task=" + taskId + ", hours=" + validated.hours);
        WorkLog created = logs.find(taskId, id).orElseThrow();
        audit.record(projectId, teamId, "WORK_LOG", id, "WORK_LOG_CREATED", actor.id(), null, created, "");
        return created;
    }

    @Transactional
    public WorkLog edit(AccountProfile actor, long projectId, long teamId, long taskId, long logId, Command input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        var existing = logs.find(taskId, logId).orElseThrow(CollaborationException::denied);
        if (existing.authorId() != actor.id()) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.status() == TaskStatus.CANCELLED) {
            throw new CollaborationException(Code.CONFLICT, "已取消任务不能修订工作记录");
        }
        check(input.expectedVersion() != null && input.expectedVersion() > 0, "请提供记录版本号");
        var validated = validate(input);
        if (!logs.revise(logId, taskId, input.expectedVersion(), validated.content, validated.hours,
                validated.problems, validated.nextPlan, actor.id(), now())) {
            throw conflict();
        }
        projects.recordChange(actor.id(), "WORK_LOG_REVISED", logId,
                "task=" + taskId + ", version=" + (input.expectedVersion() + 1));
        WorkLog updated = logs.find(taskId, logId).orElseThrow();
        audit.record(projectId, teamId, "WORK_LOG", logId, "WORK_LOG_REVISED", actor.id(), existing, updated, "");
        return updated;
    }

    @Transactional
    public WorkLog verify(AccountProfile actor, long projectId, long teamId, long taskId, long logId, VerifyCommand input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!isVerifier(actor, team)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        WorkLog before = logs.find(taskId, logId).orElseThrow(CollaborationException::denied);
        check(input.status() == WorkLog.VerifyStatus.VERIFIED || input.status() == WorkLog.VerifyStatus.INVALID,
                "核对结果须为有效或无效");
        String note = input.status() == WorkLog.VerifyStatus.INVALID
                ? required(input.note(), 255, "无效核对说明")
                : optional(input.note(), 255, "核对说明");
        if (!logs.verify(logId, taskId, input.expectedVersion(), input.status(), actor.id(), note, now())) {
            throw conflict();
        }
        projects.recordChange(actor.id(), "WORK_LOG_VERIFIED", logId,
                "task=" + taskId + ", version=" + input.expectedVersion() + ", status=" + input.status());
        WorkLog updated = logs.find(taskId, logId).orElseThrow();
        audit.record(projectId, teamId, "WORK_LOG", logId, "WORK_LOG_VERIFIED", actor.id(), before, updated,
                note);
        return updated;
    }

    private record Validated(String content, BigDecimal hours, String problems, String nextPlan) {}

    private Validated validate(Command c) {
        check(c != null, "请填写工作记录内容");
        String content = required(c.content(), 8000, "完成内容");
        BigDecimal hours = c.hoursSpent();
        check(hours != null && hours.signum() >= 0 && hours.compareTo(BigDecimal.valueOf(1000)) < 0
                && hours.stripTrailingZeros().scale() <= 1, "投入时间须为 0～999.9 小时，最多一位小数");
        String problems = optional(c.problems(), 4000, "遇到的问题");
        String nextPlan = optional(c.nextPlan(), 4000, "下一步计划");
        return new Validated(content, hours.setScale(1), problems, nextPlan);
    }

    private static boolean isVerifier(AccountProfile actor, Team team) {
        return actor.role() == UserAccount.Role.TEACHER || team.isLeader(actor.id());
    }

    private static boolean canRecord(AccountProfile actor, Team team, Task task) {
        return isVerifier(actor, team) || team.members().stream()
                .filter(m -> m.active() && m.accountId() == actor.id())
                .anyMatch(m -> task.assignments().stream().anyMatch(a -> a.memberId() == m.id()));
    }

    private static String fingerprint(Validated v) {
        return digest(v.content.length() + ":" + v.content
                + "|" + v.hours.toPlainString()
                + "|" + v.problems.length() + ":" + v.problems
                + "|" + v.nextPlan.length() + ":" + v.nextPlan);
    }

    private static String digest(String value) {
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
