package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;
import static org.example.teampulse.domain.TaskStatus.*;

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
public class TaskStatusService {
    private final GroupService groups;
    private final ProjectRepository projects;
    private final TaskRepository tasks;
    private final HistoryRepository history;
    private final SchedulePlanService schedules;
    private final AuditRecorder audit;

    public TaskStatusService(GroupService groups, ProjectRepository projects, TaskRepository tasks,
                             HistoryRepository history, SchedulePlanService schedules, AuditRecorder audit) {
        this.groups = groups;
        this.projects = projects;
        this.tasks = tasks;
        this.history = history;
        this.schedules = schedules;
        this.audit = audit;
    }

    public record Change(TaskStatus target, long rowVersion, String reason, Long successorMemberId) {}
    public record Detail(Task task, List<TaskStatusHistory> history, boolean blocked,
                         TaskDependency.BlockingInfo blockingInfo, List<TaskStatus> allowed) {}

    public Detail detail(AccountProfile actor, long projectId, long teamId, long taskId) {
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        var blockingInfo = schedules.blockingForTask(projectId, taskId);
        boolean blocked = blockingInfo.blocked();
        boolean writable = projects.project(projectId, false).orElseThrow().isEditable();
        List<TaskStatus> allowed = writable && canOperate(actor, team, task)
                ? targets(task.status()).stream()
                    .filter(t -> !needsReview(task.status(), t))
                    .filter(t -> manager(actor, team) || (t != CANCELLED && task.status() != CANCELLED))
                    .filter(t -> !blocked || !needsDependencies(t)).toList()
                : List.of();
        return new Detail(task, history.history(taskId), blocked, blockingInfo, allowed);
    }

    private static boolean manager(AccountProfile actor, Team team) {
        return actor.role() == UserAccount.Role.TEACHER || team.isLeader(actor.id());
    }

    private static boolean canOperate(AccountProfile actor, Team team, Task task) {
        return manager(actor, team) || team.members().stream()
                .filter(m -> m.active() && m.accountId() == actor.id())
                .anyMatch(m -> task.assignments().stream().anyMatch(a -> a.memberId() == m.id()));
    }

    // 图 3-39。涉及成果的边只能由审核服务在同一事务中触发。
    static List<TaskStatus> targets(TaskStatus source) {
        return switch (source) {
            case NOT_STARTED -> List.of(IN_PROGRESS, CANCELLED);
            case IN_PROGRESS -> List.of(REVIEWING, PAUSED, CANCELLED);
            case REVIEWING -> List.of(DONE, IN_PROGRESS);
            case DONE -> List.of(REVIEWING);
            case PAUSED -> List.of(IN_PROGRESS, CANCELLED);
            case CANCELLED -> List.of(NOT_STARTED);
        };
    }

    private static boolean needsReview(TaskStatus from, TaskStatus to) {
        return from == REVIEWING || to == REVIEWING || to == DONE;
    }

    private static boolean needsDependencies(TaskStatus target) {
        return target == IN_PROGRESS || target == NOT_STARTED || target == REVIEWING;
    }

    @Transactional
    public Detail transition(AccountProfile actor, long projectId, long teamId, long taskId, Change input) {
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        var team = groups.visibleTeam(actor, projectId, teamId);
        var task = tasks.find(teamId, taskId).orElseThrow(CollaborationException::denied);
        if (!canOperate(actor, team, task)) throw denied();
        if (!project.isEditable()) throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，仅可查阅");
        if (task.rowVersion() != input.rowVersion()) throw conflict();
        var target = input.target();
        check(target != null, "请选择目标状态");
        if (!targets(task.status()).contains(target)) throw new CollaborationException(Code.CONFLICT,
                "当前状态不允许此操作，请重新读取任务");
        if (needsReview(task.status(), target)) throw new CollaborationException(Code.CONFLICT,
                "此操作须通过关联成果的提交、审核或复核流程完成");
        if ((target == CANCELLED || task.status() == CANCELLED) && !manager(actor, team)) throw denied();
        String reason = input.reason() == null ? "" : input.reason().strip();
        if (target == PAUSED || target == CANCELLED || task.status() == CANCELLED) {
            reason = required(reason, 255, "变更原因");
        }
        check(reason.length() <= 255, "原因最多 255 字");
        if (needsDependencies(target) && history.blocked(taskId)) {
            throw new CollaborationException(Code.CONFLICT, "前置任务尚未完成，请先处理依赖关系");
        }
        long owner = task.ownerId();
        var active = team.activeMemberIds();
        boolean replace = target == NOT_STARTED && !active.contains(owner);
        Long successor = input.successorMemberId();
        if (replace) {
            check(successor != null && active.contains(successor),
                    "原负责人已离组或停用，请指定本组有效成员承接");
        } else {
            check(successor == null, "仅在恢复任务且原负责人失效时可指定承接人");
        }
        if (!history.transition(task, target, actor.id(), reason, null)) throw conflict();
        audit.record(projectId, teamId, "TASK", taskId, "TASK_STATUS_CHANGED", actor.id(),
                Map.of("status", task.status().name()), Map.of("status", target.name()), reason);
        if (target == NOT_STARTED) {
            // 从取消时的分工判断是否需要追加新版本，避免漏掉取消期间离组的参与人。
            var members = task.retainedAssignments(replace ? successor : owner, active);
            if (replace || members.size() != task.assignments().size()) {
                var restored = tasks.find(teamId, taskId).orElseThrow(CollaborationException::conflict);
                tasks.reviseAssignments(restored, members, actor.id());
            }
            tasks.ensureCurrentPlan(projectId, taskId, actor.id());
        }
        return detail(actor, projectId, teamId, taskId);
    }

    // R07 受控入口：仅由审核服务在同一事务内调用，保持状态写入单点约束（图 3-26、3-39、3-43）。
    long transitionByReview(Task before, TaskStatus target, long operatorId, String reason, long evidenceId) {
        if (!targets(before.status()).contains(target) || !needsReview(before.status(), target)) {
            throw new CollaborationException(Code.CONFLICT, "当前状态不允许此审核流转，请刷新任务");
        }
        if (needsDependencies(target) && history.blocked(before.id())) {
            throw new CollaborationException(Code.CONFLICT, "前置任务尚未完成，暂不能提交审核");
        }
        if (!history.transition(before, target, operatorId, reason, evidenceId)) {
            throw conflict();
        }
        return before.rowVersion() + 1;
    }
}
