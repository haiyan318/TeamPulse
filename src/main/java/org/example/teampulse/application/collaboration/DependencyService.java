package org.example.teampulse.application.collaboration;

import static org.example.teampulse.application.collaboration.CollaborationException.*;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.example.teampulse.application.auth.AccountProfile;
import org.example.teampulse.domain.*;
import org.example.teampulse.domain.TaskDependency.Edge;
import org.example.teampulse.repository.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 图 3-13、3-32、3-34：前置依赖维护与验环服务。
 * 写库提交与提交后分析刷新严格拆分，确保刷新失败不伪装为依赖回滚，而是返回 PENDING_REFRESH。
 */
@Service
public class DependencyService {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    private final ProjectService projectService;
    private final ProjectRepository projects;
    private final MembershipRepository memberships;
    private final DependencyRepository dependencies;
    private final ScheduleRepository schedules;
    private final DependencyValidator validator;
    private final SchedulePlanService schedulePlanService;
    private final TransactionTemplate tx;

    public DependencyService(ProjectService projectService, ProjectRepository projects,
                             MembershipRepository memberships, DependencyRepository dependencies,
                             ScheduleRepository schedules, DependencyValidator validator,
                             SchedulePlanService schedulePlanService, TransactionTemplate tx) {
        this.projectService = projectService;
        this.projects = projects;
        this.memberships = memberships;
        this.dependencies = dependencies;
        this.schedules = schedules;
        this.validator = validator;
        this.schedulePlanService = schedulePlanService;
        this.tx = tx;
    }

    public record SingleRequest(long preTaskId, long taskId, long expectedDepVersion) {}
    public record BatchRequest(long expectedDepVersion, List<Edge> addEdges, List<Edge> removeEdges) {}
    public record PolicyRequest(boolean allowCrossTeamRef) {}

    public record ProjectDependenciesView(long projectId, long depVersion, boolean allowCrossTeamRef,
                                          List<TaskDependency> edges,
                                          List<TaskDependency.TaskNode> tasks,
                                          List<TaskDependency.BlockingInfo> blockingItems) {}

    public record ChangeResult(boolean saved, boolean changed, long depVersion,
                               CriticalPathResult.AnalysisStatus analysisStatus,
                               List<Edge> added, List<Edge> removed,
                               List<Edge> skippedDuplicates, List<Edge> ignoredNotFound,
                               List<String> warnings, List<Long> topoOrder,
                               List<TaskDependency.BlockingInfo> blockingItems,
                               String notice) {}

    private record CommitResult(boolean changed, long depVersion, List<Edge> added, List<Edge> removed,
                                List<Edge> skippedDuplicates, List<Edge> ignoredNotFound,
                                List<String> warnings, String notice) {}

    public ProjectDependenciesView overview(AccountProfile actor, long projectId) {
        projectService.detail(actor, projectId);
        boolean isTeacher = actor.role() == UserAccount.Role.TEACHER;
        boolean allowCross = dependencies.allowCrossTeamRef(projectId);
        Set<Long> visibleTeams = visibleTeams(actor, projectId);
        var allTasks = dependencies.projectTasks(projectId);
        List<TaskDependency.TaskNode> visibleTasks = isTeacher || allowCross
                ? allTasks
                : allTasks.stream().filter(t -> visibleTeams.contains(t.teamId())).toList();
        Set<Long> visibleTaskIds = new HashSet<>();
        visibleTasks.forEach(t -> visibleTaskIds.add(t.id()));
        var edges = dependencies.listByProject(projectId).stream()
                .filter(d -> isTeacher || (visibleTaskIds.contains(d.taskId()) && visibleTaskIds.contains(d.preTaskId())))
                .toList();
        var blocking = (isTeacher || allowCross
                ? schedulePlanService.blockingForProject(projectId).stream()
                        .filter(b -> isTeacher || visibleTaskIds.contains(b.taskId()))
                        .toList()
                : schedulePlanService.blockingForScopedProject(projectId, visibleTaskIds));
        return new ProjectDependenciesView(projectId, dependencies.depVersion(projectId),
                allowCross, edges, visibleTasks, blocking);
    }

    public boolean updateCrossTeamPolicy(AccountProfile actor, long projectId, boolean allow) {
        return Boolean.TRUE.equals(tx.execute(status -> {
            projects.project(projectId, true).orElseThrow(CollaborationException::denied);
            projectService.lockOwnedProject(actor, projectId);
            dependencies.setAllowCrossTeamRef(projectId, allow, actor.id(), now());
            projects.recordChange(actor.id(), "DEP_POLICY_UPDATED", projectId, "allowCrossTeamRef=" + allow);
            return allow;
        }));
    }

    public ChangeResult addSingle(AccountProfile actor, long projectId, SingleRequest input) {
        check(input != null, "请提供依赖参数");
        return applyBatch(actor, projectId, new BatchRequest(
                input.expectedDepVersion(), List.of(new Edge(input.preTaskId(), input.taskId())), List.of()));
    }

    public ChangeResult removeSingle(AccountProfile actor, long projectId, SingleRequest input) {
        check(input != null, "请提供依赖参数");
        return applyBatch(actor, projectId, new BatchRequest(
                input.expectedDepVersion(), List.of(), List.of(new Edge(input.preTaskId(), input.taskId()))));
    }

    public ChangeResult applyBatch(AccountProfile actor, long projectId, BatchRequest input) {
        check(input != null, "请提供批量依赖参数");
        List<Edge> addEdges = input.addEdges() == null ? List.of() : input.addEdges();
        List<Edge> removeEdges = input.removeEdges() == null ? List.of() : input.removeEdges();

        // 阶段一：事务内完成原始请求全量校验 → 项目行锁与版本核对 → 净变更归类 → 候选图 DFS 验环 → 落库递增 dep_version
        CommitResult committed = tx.execute(status -> commitBatch(actor, projectId, input.expectedDepVersion(),
                addEdges, removeEdges));
        Objects.requireNonNull(committed);

        // 阶段二（事务外）：若无有效净变更，直接复用或返回当前分析；若有有效变更，触发提交后分析刷新
        if (!committed.changed()) {
            var currentAnalysis = schedulePlanService.getOrCompute(projectId, false);
            return new ChangeResult(true, false, committed.depVersion(), currentAnalysis.analysisStatus(),
                    committed.added(), committed.removed(), committed.skippedDuplicates(),
                    committed.ignoredNotFound(), committed.warnings(), currentAnalysis.topoOrder(),
                    currentAnalysis.blockingItems(), committed.notice());
        }

        try {
            var refreshed = schedulePlanService.refreshAfterDependencyChange(projectId);
            return new ChangeResult(true, true, committed.depVersion(), refreshed.analysisStatus(),
                    committed.added(), committed.removed(), committed.skippedDuplicates(),
                    committed.ignoredNotFound(), committed.warnings(), refreshed.topoOrder(),
                    refreshed.blockingItems(), committed.notice());
        } catch (RuntimeException refreshError) {
            // 提交后刷新失败绝不伪装成回滚：标旧快照失效并返回 PENDING_REFRESH
            try {
                schedulePlanService.markSnapshotsExpired(projectId);
            } catch (RuntimeException ignored) {
            }
            return new ChangeResult(true, true, committed.depVersion(),
                    CriticalPathResult.AnalysisStatus.PENDING_REFRESH,
                    committed.added(), committed.removed(), committed.skippedDuplicates(),
                    committed.ignoredNotFound(), committed.warnings(), List.of(),
                    List.of(), "依赖关系已保存，但计划分析刷新失败，请稍后重新刷新分析");
        }
    }

    private CommitResult commitBatch(AccountProfile actor, long projectId, long expectedDepVersion,
                                     List<Edge> addEdges, List<Edge> removeEdges) {
        // 0. 必须先在事务内对 project 行加排他锁，再执行任何普通 SELECT（防止 MySQL REPEATABLE READ 读到锁前旧快照）
        var project = projects.project(projectId, true).orElseThrow(CollaborationException::denied);

        // 1. 登录与项目可见性校验
        projectService.detail(actor, projectId);
        boolean isTeacher = actor.role() == UserAccount.Role.TEACHER;
        Set<Long> managedTeams = new HashSet<>();
        Set<Long> visibleTeams = visibleTeams(actor, projectId);
        if (!isTeacher) {
            var teams = memberships.teams(projectId, actor.id(), 0, 200);
            for (var t : teams) {
                if (t.isLeader(actor.id())) managedTeams.add(t.id());
            }
            if (managedTeams.isEmpty()) throw denied();
        }

        // 2. 原始请求全量校验（先校验权限、同项目、可编辑、同边增删冲突、自依赖及新增边已取消端点）
        boolean allowCross = dependencies.allowCrossTeamRef(projectId);
        Map<Long, TaskDependency.TaskNode> taskMap = new LinkedHashMap<>();
        for (var t : dependencies.projectTasks(projectId)) {
            taskMap.put(t.id(), t);
        }
        validator.validateRawRequest(isTeacher, managedTeams, visibleTeams, allowCross,
                project.isEditable(), taskMap, addEdges, removeEdges);

        // 3. 项目行锁内核对 dep_version（使用当前读 FOR UPDATE）
        long currentDepVersion = dependencies.lockDepVersion(projectId);
        if (currentDepVersion != expectedDepVersion) {
            throw new CollaborationException(Code.CONFLICT, "DEP_VERSION_CONFLICT",
                    "依赖版本已变更，请刷新后重试（当前版本：" + currentDepVersion + "）",
                    Map.of("currentDepVersion", currentDepVersion));
        }

        // 4. 归类净新增、净删除、同向重复与不存在删除项（使用当前读 FOR UPDATE 读取既有依赖边）
        Set<Edge> existing = new LinkedHashSet<>();
        for (var d : dependencies.listByProjectForUpdate(projectId)) {
            existing.add(new Edge(d.preTaskId(), d.taskId()));
        }
        List<Edge> netAdd = new ArrayList<>();
        List<Edge> skippedDuplicates = new ArrayList<>();
        Set<Edge> seenAdd = new LinkedHashSet<>();
        for (var e : addEdges) {
            if (!seenAdd.add(e)) continue;
            if (existing.contains(e)) {
                skippedDuplicates.add(e);
            } else {
                netAdd.add(e);
            }
        }
        List<Edge> netRemove = new ArrayList<>();
        List<Edge> ignoredNotFound = new ArrayList<>();
        Set<Edge> seenRemove = new LinkedHashSet<>();
        for (var e : removeEdges) {
            if (!seenRemove.add(e)) continue;
            if (existing.contains(e)) {
                netRemove.add(e);
            } else {
                ignoredNotFound.add(e);
            }
        }

        // 5. 无有效净变更：不写库、不升版
        if (netAdd.isEmpty() && netRemove.isEmpty()) {
            String notice;
            if (addEdges.isEmpty() && removeEdges.isEmpty()) {
                notice = "本次未提交任何依赖变更";
            } else if (!skippedDuplicates.isEmpty() && ignoredNotFound.isEmpty()) {
                notice = "该前置依赖已存在，未重复添加";
            } else if (!ignoredNotFound.isEmpty() && skippedDuplicates.isEmpty()) {
                notice = "指定删除的依赖不存在，未发生变更";
            } else {
                notice = "提交项均为已存在或不存在的依赖，未发生实际变更";
            }
            return new CommitResult(false, currentDepVersion, List.of(), List.of(),
                    skippedDuplicates, ignoredNotFound, List.of(), notice);
        }

        // 6. 构造候选图并执行 DFS 环检测（成环抛出 422 整批回滚）
        Set<Edge> candidate = new LinkedHashSet<>(existing);
        netRemove.forEach(candidate::remove);
        candidate.addAll(netAdd);
        validator.assertAcyclic(candidate);

        // 7. 传递冗余提示
        List<String> warnings = validator.transitiveWarnings(netAdd, candidate);

        // 8. 同事务落库、递增 dep_version、标记旧快照失效并留痕
        var now = now();
        for (var e : netRemove) {
            dependencies.deleteEdge(projectId, e.preTaskId(), e.taskId());
        }
        for (var e : netAdd) {
            dependencies.insertEdge(projectId, e.preTaskId(), e.taskId(), actor.id(), now);
        }
        if (!dependencies.compareAndIncrementDepVersion(projectId, currentDepVersion)) {
            long latestVersion = dependencies.lockDepVersion(projectId);
            throw new CollaborationException(Code.CONFLICT, "DEP_VERSION_CONFLICT",
                    "依赖版本已变更，请刷新后重试（当前版本：" + latestVersion + "）",
                    Map.of("currentDepVersion", latestVersion));
        }
        long nextVersion = currentDepVersion + 1;
        schedules.expireSnapshots(projectId);
        projects.recordChange(actor.id(), "DEPENDENCY_UPDATED", projectId,
                "depVersion=" + nextVersion + ", added=" + netAdd.size() + ", removed=" + netRemove.size());
        return new CommitResult(true, nextVersion, netAdd, netRemove,
                skippedDuplicates, ignoredNotFound, warnings, "前置依赖已更新");
    }

    private Set<Long> visibleTeams(AccountProfile actor, long projectId) {
        Set<Long> set = new HashSet<>();
        if (actor.role() == UserAccount.Role.TEACHER) {
            memberships.teams(projectId, null, 0, 200).forEach(t -> set.add(t.id()));
        } else {
            memberships.teams(projectId, actor.id(), 0, 200).forEach(t -> set.add(t.id()));
        }
        return set;
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZONE).truncatedTo(ChronoUnit.MICROS);
    }
}
