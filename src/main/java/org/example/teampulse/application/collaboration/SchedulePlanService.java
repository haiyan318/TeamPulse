package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class SchedulePlanService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final DependencyRepository dependencies;
    private final ScheduleRepository schedules;
    private final CriticalPathAnalyzer analyzer;

    public SchedulePlanService(ProjectService projectService, ProjectRepository projects,
                               MembershipRepository memberships, DependencyRepository dependencies,
                               ScheduleRepository schedules, CriticalPathAnalyzer analyzer) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.dependencies = dependencies;
        this.schedules = schedules;
        this.analyzer = analyzer;
    }

    public record TaskPlanPatch(long taskId, LocalDate plannedStartDate, LocalDate plannedDueDate, Integer plannedDays) {}
    public record AppendPlanCommand(String changeReason, List<TaskPlanPatch> items) {}
    public record AppendPlanOutcome(SchedulePlan.Version version, CriticalPathResult analysis) {}

    public List<SchedulePlan.Version> listVersions(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        return schedules.listVersions(projectId);
    }

    @Transactional
    public AppendPlanOutcome appendPlanVersion(AccountProfile actor, long projectId, AppendPlanCommand input) {
        projectService.detail(actor, projectId);
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);
        if (!project.isEditable()) {
            throw new CollaborationException(Code.PROJECT_CLOSED, "项目已关闭，禁止调整计划版本");
        }
        check(input != null && input.items() != null && !input.items().isEmpty(), "请提供至少一项任务计划调整");
        String reason = optional(input.changeReason(), 255, "计划变更原因");

        boolean isTeacher = actor.role() == UserAccount.Role.TEACHER;
        Set<Long> managedTeams = new HashSet<>();
        if (!isTeacher) {
            var teams = memberships.teams(projectId, actor.id(), 0, 200);
            for (var t : teams) {
                if (t.isLeader(actor.id())) managedTeams.add(t.id());
            }
            if (managedTeams.isEmpty()) throw denied();
        }

        Map<Long, TaskDependency.TaskNode> taskMap = new LinkedHashMap<>();
        for (var t : dependencies.projectTasks(projectId)) {
            taskMap.put(t.id(), t);
        }

        Set<Long> seen = new HashSet<>();
        for (var patch : input.items()) {
            check(patch != null && patch.taskId() > 0, "任务编号无效");
            check(seen.add(patch.taskId()), "同一批次包含重复的任务 T" + patch.taskId());
            var task = taskMap.get(patch.taskId());
            if (task == null) throw denied();
            if (!isTeacher && !managedTeams.contains(task.teamId())) throw denied();
            if (task.status() == TaskStatus.CANCELLED) {
                throw new CollaborationException(Code.CONFLICT, "已取消任务 T" + task.id() + " 不能纳入计划调整");
            }
            check(patch.plannedStartDate() != null && patch.plannedDueDate() != null, "请填写计划开始与截止日期");
            check(patch.plannedStartDate().getYear() >= 1000 && patch.plannedDueDate().getYear() <= 9999
                    && !patch.plannedStartDate().isAfter(patch.plannedDueDate()), "开始日期不能晚于截止日期");
            if (patch.plannedDays() != null) {
                check(patch.plannedDays() > 0, "计划工期（工作日）须为正整数");
            }
            if (!schedules.updateTaskPlanDates(task.id(), projectId,
                    patch.plannedStartDate(), patch.plannedDueDate(), patch.plannedDays())) {
                throw conflict();
            }
        }

        var now = now();
        long versionId = schedules.appendPlanVersion(projectId, actor.id(), reason, now);
        projects.recordChange(actor.id(), "SCHEDULE_PLAN_APPENDED", versionId,
                "project=" + projectId + ", tasks=" + seen + (reason.isEmpty() ? "" : ", reason=" + reason));

        var version = schedules.findVersion(projectId, versionId).orElseThrow();
        var analysis = computeAndPersistSnapshot(projectId);
        return new AppendPlanOutcome(version, analysis);
    }

    /**
     * A+D 交接接口：按 plan_query_at / query_mode 查询历史计划基线，绝不回退 task.due_date 冒充历史基线。
     */
    public List<SchedulePlan.ResolvedBaseline> resolveBaselines(AccountProfile actor, long projectId,
                                                                List<Long> taskIds, LocalDateTime planQueryAt,
                                                                SchedulePlan.QueryMode queryMode,
                                                                LocalDateTime evalWindowEndAt) {
        projectService.detail(actor, projectId);
        check(taskIds != null && !taskIds.isEmpty(), "请指定待查询的任务编号");
        SchedulePlan.QueryMode mode = queryMode == null ? SchedulePlan.QueryMode.LATEST_AT_OR_BEFORE : queryMode;
        if (mode == SchedulePlan.QueryMode.LATEST_AT_OR_BEFORE) {
            check(planQueryAt != null, "请提供计划基线查询时点 planQueryAt");
        } else {
            check(evalWindowEndAt != null, "请提供窗口截止时点 evalWindowEndAt");
        }

        boolean isTeacher = actor.role() == UserAccount.Role.TEACHER;
        Set<Long> visibleTeams = new HashSet<>();
        if (!isTeacher) {
            memberships.teams(projectId, actor.id(), 0, 200).forEach(t -> visibleTeams.add(t.id()));
        }
        Map<Long, TaskDependency.TaskNode> taskMap = new HashMap<>();
        for (var t : dependencies.projectTasks(projectId)) {
            taskMap.put(t.id(), t);
        }

        List<SchedulePlan.ResolvedBaseline> results = new ArrayList<>();
        for (Long taskId : taskIds) {
            check(taskId != null && taskId > 0, "任务编号无效");
            var task = taskMap.get(taskId);
            if (task == null || (!isTeacher && !visibleTeams.contains(task.teamId()))) {
                throw denied();
            }
            Optional<SchedulePlan.ResolvedBaseline> found = mode == SchedulePlan.QueryMode.LATEST_AT_OR_BEFORE
                    ? schedules.resolveLatestAtOrBefore(projectId, taskId, planQueryAt)
                    : schedules.resolveFirstWithin(projectId, taskId, evalWindowEndAt);
            results.add(found.orElse(new SchedulePlan.ResolvedBaseline(
                    projectId, taskId, null, null, null, null, null, null,
                    "WEEKDAY_MON_FRI", "Asia/Shanghai", SchedulePlan.BaselineStatus.MISSING)));
        }
        return results;
    }

    @Transactional
    public CriticalPathResult criticalPath(AccountProfile actor, long projectId, boolean forceRefresh) {
        projectService.detail(actor, projectId);
        return getOrCompute(projectId, forceRefresh);
    }

    public CriticalPathResult snapshotById(AccountProfile actor, long projectId, long snapshotId) {
        projectService.detail(actor, projectId);
        return schedules.findSnapshotById(projectId, snapshotId)
                .orElseThrow(() -> new CollaborationException(Code.INVALID_INPUT, "未找到指定的关键路径快照"));
    }

    /**
     * 供 R08 提交依赖后在独立事务中刷新快照；若抛出异常，由 R08 降级为 PENDING_REFRESH 而不回滚依赖。
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public CriticalPathResult refreshAfterDependencyChange(long projectId) {
        return computeAndPersistSnapshot(projectId);
    }

    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public void markSnapshotsExpired(long projectId) {
        schedules.expireSnapshots(projectId);
    }

    @Transactional
    public CriticalPathResult getOrCompute(long projectId, boolean forceRefresh) {
        var triple = schedules.versionTriple(projectId);
        if (!forceRefresh) {
            var cached = schedules.findSnapshot(projectId, triple);
            if (cached.isPresent() && cached.get().snapshotStatus() == CriticalPathResult.SnapshotStatus.VALID) {
                return cached.get();
            }
        }
        return computeAndPersistSnapshot(projectId);
    }

    public TaskDependency.BlockingInfo blockingForTask(long projectId, long taskId) {
        var tasks = dependencies.projectTasks(projectId);
        var edges = dependencies.listByProject(projectId).stream()
                .map(d -> new TaskDependency.Edge(d.preTaskId(), d.taskId())).toList();
        return analyzer.computeBlockingForTask(taskId, tasks, edges);
    }

    public List<TaskDependency.BlockingInfo> blockingForProject(long projectId) {
        var tasks = dependencies.projectTasks(projectId);
        var edges = dependencies.listByProject(projectId).stream()
                .map(d -> new TaskDependency.Edge(d.preTaskId(), d.taskId())).toList();
        return analyzer.computeBlocking(tasks, edges);
    }

    private CriticalPathResult computeAndPersistSnapshot(long projectId) {
        var triple = schedules.versionTriple(projectId);
        var tasks = dependencies.projectTasks(projectId);
        var edges = dependencies.listByProject(projectId).stream()
                .map(d -> new TaskDependency.Edge(d.preTaskId(), d.taskId())).toList();
        var computed = analyzer.analyze(projectId, triple, tasks, edges, now());
        long snapshotId = schedules.saveSnapshot(computed);
        return new CriticalPathResult(snapshotId, computed.projectId(), computed.depVersion(),
                computed.planVersionId(), computed.scheduleStateVersion(), computed.snapshotStatus(),
                computed.analysisStatus(), computed.totalDays(), computed.topoOrder(), computed.criticalPaths(),
                computed.nodeMetrics(), computed.pausedTaskIds(), computed.pausedOnCritical(),
                computed.missingPlanTaskIds(), computed.blockingItems(), computed.computedAt());
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
