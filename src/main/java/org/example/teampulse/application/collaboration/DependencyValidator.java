package org.example.teampulse.application.collaboration;

import java.util.*;
import org.example.teampulse.domain.TaskDependency;
import org.example.teampulse.domain.TaskStatus;
import org.springframework.stereotype.Component;

/**
 * 图 3-32、3-34 «control»：依赖原始请求全量校验、候选图 DFS 成环检测与传递冗余提示。
 */
@Component
public class DependencyValidator {

    public void validateRawRequest(boolean isTeacher, Set<Long> managedTeamIds, Set<Long> visibleTeamIds,
                                   boolean allowCrossTeamRef, boolean projectEditable,
                                   Map<Long, TaskDependency.TaskNode> projectTasks,
                                   List<TaskDependency.Edge> addEdges, List<TaskDependency.Edge> removeEdges) {
        // 1. 权限、维护范围与同项目边界（在判重和净变更之前全量校验，越权或跨项目一律 403 且不泄露任务存在性）
        for (var e : addEdges) {
            checkEdgeScope(isTeacher, managedTeamIds, visibleTeamIds, allowCrossTeamRef, true, projectTasks, e);
        }
        for (var e : removeEdges) {
            checkEdgeScope(isTeacher, managedTeamIds, visibleTeamIds, allowCrossTeamRef, false, projectTasks, e);
        }

        // 2. 项目可编辑性
        if (!projectEditable) {
            throw new CollaborationException(CollaborationException.Code.PROJECT_CLOSED,
                    "PROJECT_CLOSED", "项目已关闭，禁止修改前置依赖", null);
        }

        // 3. 同边同时增删冲突
        Set<TaskDependency.Edge> addSet = new LinkedHashSet<>(addEdges);
        List<TaskDependency.Edge> conflicts = new ArrayList<>();
        for (var e : removeEdges) {
            if (addSet.contains(e) && !conflicts.contains(e)) {
                conflicts.add(e);
            }
        }
        if (!conflicts.isEmpty()) {
            throw new CollaborationException(CollaborationException.Code.UNPROCESSABLE,
                    "DEP_CONFLICTING_BATCH_OP", "同一依赖边不能在同一批次中同时新增和删除",
                    Map.of("conflicts", conflicts));
        }

        // 4. 自依赖检查（覆盖全部 addEdges 和 removeEdges）
        for (var e : addEdges) {
            if (e.taskId() == e.preTaskId()) {
                throw new CollaborationException(CollaborationException.Code.UNPROCESSABLE,
                        "DEP_SELF_LOOP", "任务不能依赖自身（T" + e.taskId() + "）",
                        Map.of("taskId", e.taskId()));
            }
        }
        for (var e : removeEdges) {
            if (e.taskId() == e.preTaskId()) {
                throw new CollaborationException(CollaborationException.Code.UNPROCESSABLE,
                        "DEP_SELF_LOOP", "任务不能依赖自身（T" + e.taskId() + "）",
                        Map.of("taskId", e.taskId()));
            }
        }

        // 5. addEdges 两端任务非 CANCELLED（显式保留 removeEdges 删除已取消前置边的调整路径）
        for (var e : addEdges) {
            var target = projectTasks.get(e.taskId());
            var pre = projectTasks.get(e.preTaskId());
            if (target.status() == TaskStatus.CANCELLED || pre.status() == TaskStatus.CANCELLED) {
                long cancelledId = pre.status() == TaskStatus.CANCELLED ? pre.id() : target.id();
                throw new CollaborationException(CollaborationException.Code.UNPROCESSABLE,
                        "DEP_CANCELLED_TASK", "不能对已取消的任务 T" + cancelledId + " 新增依赖关系",
                        Map.of("cancelledTaskId", cancelledId, "edge", e));
            }
        }
    }

    private void checkEdgeScope(boolean isTeacher, Set<Long> managedTeamIds, Set<Long> visibleTeamIds,
                                boolean allowCrossTeamRef, boolean isAdd,
                                Map<Long, TaskDependency.TaskNode> projectTasks,
                                TaskDependency.Edge e) {
        if (e == null || e.taskId() <= 0 || e.preTaskId() <= 0) {
            throw CollaborationException.denied();
        }
        var target = projectTasks.get(e.taskId());
        var pre = projectTasks.get(e.preTaskId());
        // 任务不存在于当前项目（含跨项目引用）直接返回 403，不泄露任务是否存在
        if (target == null || pre == null) {
            throw CollaborationException.denied();
        }
        if (isTeacher) {
            // 教师按负责课程项目授权；关闭跨组开关后禁止新增跨组依赖，但允许教师移除历史遗留跨组边
            if (isAdd && !allowCrossTeamRef && target.teamId() != pre.teamId()) {
                throw CollaborationException.denied();
            }
            return;
        }
        // 组长：目标任务必须属于自己担任组长的小组
        if (!managedTeamIds.contains(target.teamId())) {
            throw CollaborationException.denied();
        }
        // 前置任务：默认限同组；开启跨组只读授权时允许引用有权查看的同项目他组任务
        if (pre.teamId() != target.teamId()) {
            if (!allowCrossTeamRef || !visibleTeamIds.contains(pre.teamId())) {
                throw CollaborationException.denied();
            }
        }
    }

    /**
     * 在候选图上执行三色 DFS 成环检测；发现环即抛出 422 DEP_CYCLE_DETECTED 并返回完整环路径。
     */
    public void assertAcyclic(Collection<TaskDependency.Edge> candidateEdges) {
        Map<Long, List<Long>> adj = new TreeMap<>();
        TreeSet<Long> nodes = new TreeSet<>();
        for (var e : candidateEdges) {
            adj.computeIfAbsent(e.preTaskId(), k -> new ArrayList<>()).add(e.taskId());
            nodes.add(e.preTaskId());
            nodes.add(e.taskId());
        }
        adj.values().forEach(Collections::sort);

        Map<Long, Integer> color = new HashMap<>(); // 0=white, 1=gray, 2=black
        Map<Long, Long> parent = new HashMap<>();
        for (long u : nodes) {
            if (color.getOrDefault(u, 0) == 0) {
                List<Long> cycle = dfs(u, adj, color, parent);
                if (cycle != null) {
                    String pathText = String.join(" → ", cycle.stream().map(id -> "T" + id).toList());
                    throw new CollaborationException(CollaborationException.Code.UNPROCESSABLE,
                            "DEP_CYCLE_DETECTED", "检测到循环依赖，本次变更已整批回滚：" + pathText,
                            Map.of("cyclePath", cycle));
                }
            }
        }
    }

    private List<Long> dfs(long u, Map<Long, List<Long>> adj, Map<Long, Integer> color, Map<Long, Long> parent) {
        color.put(u, 1);
        for (long v : adj.getOrDefault(u, List.of())) {
            int state = color.getOrDefault(v, 0);
            if (state == 1) {
                LinkedList<Long> cycle = new LinkedList<>();
                cycle.addFirst(v);
                long cur = u;
                while (cur != v) {
                    cycle.addFirst(cur);
                    cur = parent.get(cur);
                }
                cycle.addFirst(v);
                return cycle;
            }
            if (state == 0) {
                parent.put(v, u);
                List<Long> found = dfs(v, adj, color, parent);
                if (found != null) return found;
            }
        }
        color.put(u, 2);
        return null;
    }

    /**
     * 检查净新增边是否为传递冗余边（如已有 A→B→C 再加 A→C），允许保存并给出轻提示。
     */
    public List<String> transitiveWarnings(Collection<TaskDependency.Edge> netAdd,
                                           Collection<TaskDependency.Edge> finalEdges) {
        if (netAdd.isEmpty()) return List.of();
        Map<Long, Set<Long>> adj = new HashMap<>();
        for (var e : finalEdges) {
            adj.computeIfAbsent(e.preTaskId(), k -> new HashSet<>()).add(e.taskId());
        }
        List<String> warnings = new ArrayList<>();
        for (var e : netAdd) {
            if (reachableWithoutDirect(e.preTaskId(), e.taskId(), adj)) {
                warnings.add("T" + e.preTaskId() + " → T" + e.taskId() + " 存在间接前置路径（传递冗余），已允许保存");
            }
        }
        return warnings;
    }

    private boolean reachableWithoutDirect(long start, long target, Map<Long, Set<Long>> adj) {
        Deque<Long> queue = new ArrayDeque<>();
        Set<Long> visited = new HashSet<>();
        for (long next : adj.getOrDefault(start, Set.of())) {
            if (next != target && visited.add(next)) {
                queue.add(next);
            }
        }
        while (!queue.isEmpty()) {
            long cur = queue.poll();
            if (cur == target) return true;
            for (long next : adj.getOrDefault(cur, Set.of())) {
                if (visited.add(next)) queue.add(next);
            }
        }
        return false;
    }
}
