package org.example.teampulse.application.collaboration;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.domain.CriticalPathResult;
import org.example.teampulse.domain.CriticalPathResult.*;
import org.example.teampulse.domain.TaskDependency;
import org.example.teampulse.domain.TaskDependency.*;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.repository.ScheduleRepository.VersionTriple;
import org.springframework.stereotype.Component;

/**
 * 图 3-32、3-35 «control»：关键路径计算、并列路径枚举与阻塞原因识别。
 * 严格按工作日（WEEKDAY_MON_FRI 闭区间）计算，绝不以 est_hours 替代工期。
 */
@Component
public class CriticalPathAnalyzer {
    private static final int MAX_CRITICAL_PATHS = 256;

    private final TopologicalSorter sorter;

    public CriticalPathAnalyzer(TopologicalSorter sorter) {
        this.sorter = sorter;
    }

    public List<BlockingInfo> computeBlocking(Collection<TaskNode> allTasks, Collection<Edge> allEdges) {
        Map<Long, TaskNode> taskMap = new LinkedHashMap<>();
        Set<Long> activeIds = new TreeSet<>();
        for (var t : allTasks) {
            taskMap.put(t.id(), t);
            if (t.status() != TaskStatus.CANCELLED) {
                activeIds.add(t.id());
            }
        }
        Map<Long, List<Long>> incoming = new HashMap<>();
        List<Edge> activeEdges = new ArrayList<>();
        for (var e : allEdges) {
            incoming.computeIfAbsent(e.taskId(), k -> new ArrayList<>()).add(e.preTaskId());
            if (activeIds.contains(e.preTaskId()) && activeIds.contains(e.taskId())) {
                activeEdges.add(e);
            }
        }
        List<BlockingInfo> result = new ArrayList<>();
        for (var t : allTasks) {
            if (t.status() == TaskStatus.CANCELLED || t.status() == TaskStatus.DONE) continue;
            var info = blockingForSingle(t, taskMap, incoming.getOrDefault(t.id(), List.of()), activeIds, activeEdges);
            if (info.blocked()) result.add(info);
        }
        return result;
    }

    public BlockingInfo computeBlockingForTask(long taskId, Collection<TaskNode> allTasks, Collection<Edge> allEdges) {
        Map<Long, TaskNode> taskMap = new LinkedHashMap<>();
        Set<Long> activeIds = new TreeSet<>();
        for (var t : allTasks) {
            taskMap.put(t.id(), t);
            if (t.status() != TaskStatus.CANCELLED) activeIds.add(t.id());
        }
        var target = taskMap.get(taskId);
        if (target == null || target.status() == TaskStatus.CANCELLED || target.status() == TaskStatus.DONE) {
            return new BlockingInfo(taskId, false, BlockingReasonType.NONE, List.of(), Map.of(), List.of(), "");
        }
        List<Long> preIds = new ArrayList<>();
        List<Edge> activeEdges = new ArrayList<>();
        for (var e : allEdges) {
            if (e.taskId() == taskId) preIds.add(e.preTaskId());
            if (activeIds.contains(e.preTaskId()) && activeIds.contains(e.taskId())) activeEdges.add(e);
        }
        return blockingForSingle(target, taskMap, preIds, activeIds, activeEdges);
    }

    private BlockingInfo blockingForSingle(TaskNode target, Map<Long, TaskNode> taskMap, List<Long> preIds,
                                           Set<Long> activeIds, List<Edge> activeEdges) {
        List<Long> cancelled = new ArrayList<>();
        List<Long> incomplete = new ArrayList<>();
        Map<Long, String> owners = new LinkedHashMap<>();
        List<Long> sortedPre = new ArrayList<>(preIds);
        Collections.sort(sortedPre);
        for (long preId : sortedPre) {
            var pre = taskMap.get(preId);
            if (pre == null) continue;
            if (pre.status() == TaskStatus.CANCELLED) {
                cancelled.add(preId);
                owners.put(preId, pre.ownerName());
            } else if (pre.status() != TaskStatus.DONE) {
                incomplete.add(preId);
                owners.put(preId, pre.ownerName());
            }
        }
        if (cancelled.isEmpty() && incomplete.isEmpty()) {
            return new BlockingInfo(target.id(), false, BlockingReasonType.NONE, List.of(), Map.of(), List.of(), "");
        }
        List<Long> allBlocking = new ArrayList<>(cancelled);
        allBlocking.addAll(incomplete);
        List<Long> downstream = sorter.reachableDownstream(target.id(), activeIds, activeEdges);
        BlockingReasonType type = !cancelled.isEmpty()
                ? BlockingReasonType.PRE_TASK_CANCELLED
                : BlockingReasonType.PRE_TASK_INCOMPLETE;
        StringBuilder text = new StringBuilder();
        if (!cancelled.isEmpty()) {
            text.append("前置任务 ")
                    .append(String.join("、", cancelled.stream().map(id -> "T" + id).toList()))
                    .append(" 已取消，需组长删除该前置依赖或恢复前置任务");
        }
        if (!incomplete.isEmpty()) {
            if (!text.isEmpty()) text.append("；另有 ");
            text.append("前置任务 ")
                    .append(String.join("、", incomplete.stream().map(id -> "T" + id).toList()))
                    .append(" 尚未完成");
        }
        return new BlockingInfo(target.id(), true, type, List.copyOf(allBlocking),
                Collections.unmodifiableMap(owners), downstream, text.toString());
    }

    public CriticalPathResult analyze(long projectId, VersionTriple triple, Collection<TaskNode> allTasks,
                                      Collection<Edge> allEdges, LocalDateTime computedAt) {
        List<BlockingInfo> blockingItems = computeBlocking(allTasks, allEdges);

        Map<Long, TaskNode> activeMap = new LinkedHashMap<>();
        List<Long> pausedTaskIds = new ArrayList<>();
        for (var t : allTasks) {
            if (t.status() != TaskStatus.CANCELLED) {
                activeMap.put(t.id(), t);
                if (t.status() == TaskStatus.PAUSED) {
                    pausedTaskIds.add(t.id());
                }
            }
        }
        if (activeMap.isEmpty()) {
            return new CriticalPathResult(null, projectId, triple.depVersion(), triple.planVersionId(),
                    triple.scheduleStateVersion(), SnapshotStatus.VALID, AnalysisStatus.NO_ACTIVE_TASKS,
                    0, List.of(), List.of(), Map.of(), List.of(), List.of(), List.of(),
                    blockingItems, computedAt);
        }

        List<Edge> activeEdges = allEdges.stream()
                .filter(e -> activeMap.containsKey(e.preTaskId()) && activeMap.containsKey(e.taskId()))
                .toList();
        final List<Long> topo;
        try {
            topo = sorter.sort(activeMap.keySet(), activeEdges);
        } catch (IllegalStateException cycleError) {
            throw new CollaborationException(CollaborationException.Code.UNPROCESSABLE,
                    "DEP_CYCLE_DETECTED", "检测到未消除的循环依赖，无法计算关键路径，请先检查并移除成环依赖", null);
        }

        Map<Long, Integer> durations = new LinkedHashMap<>();
        List<Long> missing = new ArrayList<>();
        for (var t : activeMap.values()) {
            Integer days = resolveDurationDays(t);
            if (days == null) {
                missing.add(t.id());
            } else {
                durations.put(t.id(), days);
            }
        }
        Collections.sort(missing);
        if (!missing.isEmpty()) {
            return new CriticalPathResult(null, projectId, triple.depVersion(), triple.planVersionId(),
                    triple.scheduleStateVersion(), SnapshotStatus.VALID, AnalysisStatus.MISSING_PLAN,
                    null, topo, List.of(), Map.of(), List.copyOf(pausedTaskIds), List.of(),
                    List.copyOf(missing), blockingItems, computedAt);
        }

        Map<Long, List<Long>> preds = new HashMap<>();
        Map<Long, List<Long>> succs = new HashMap<>();
        for (long id : activeMap.keySet()) {
            preds.put(id, new ArrayList<>());
            succs.put(id, new ArrayList<>());
        }
        for (var e : activeEdges) {
            preds.get(e.taskId()).add(e.preTaskId());
            succs.get(e.preTaskId()).add(e.taskId());
        }
        succs.values().forEach(Collections::sort);

        Map<Long, Integer> es = new HashMap<>();
        Map<Long, Integer> ef = new HashMap<>();
        int totalDays = 0;
        for (long u : topo) {
            int start = 0;
            for (long p : preds.get(u)) {
                start = Math.max(start, ef.get(p));
            }
            int finish = start + durations.get(u);
            es.put(u, start);
            ef.put(u, finish);
            totalDays = Math.max(totalDays, finish);
        }

        Map<Long, Integer> ls = new HashMap<>();
        Map<Long, Integer> lf = new HashMap<>();
        for (int i = topo.size() - 1; i >= 0; i--) {
            long u = topo.get(i);
            var out = succs.get(u);
            int latestFinish = totalDays;
            if (!out.isEmpty()) {
                latestFinish = Integer.MAX_VALUE;
                for (long v : out) {
                    latestFinish = Math.min(latestFinish, ls.get(v));
                }
            }
            lf.put(u, latestFinish);
            ls.put(u, latestFinish - durations.get(u));
        }

        Map<Long, NodeMetric> metrics = new LinkedHashMap<>();
        Set<Long> criticalNodes = new TreeSet<>();
        List<Long> pausedOnCritical = new ArrayList<>();
        for (long u : topo) {
            int tf = ls.get(u) - es.get(u);
            var out = succs.get(u);
            int nextMinEs = totalDays;
            if (!out.isEmpty()) {
                nextMinEs = Integer.MAX_VALUE;
                for (long v : out) {
                    nextMinEs = Math.min(nextMinEs, es.get(v));
                }
            }
            int ff = nextMinEs - ef.get(u);
            boolean critical = tf == 0;
            boolean paused = activeMap.get(u).status() == TaskStatus.PAUSED;
            if (critical) {
                criticalNodes.add(u);
                if (paused) pausedOnCritical.add(u);
            }
            metrics.put(u, new NodeMetric(u, durations.get(u), es.get(u), ef.get(u),
                    ls.get(u), lf.get(u), tf, ff, critical, paused));
        }

        List<List<Long>> criticalPaths = new ArrayList<>();
        List<Long> starts = criticalNodes.stream().filter(u -> es.get(u) == 0).toList();
        Deque<Long> stack = new ArrayDeque<>();
        for (long s : starts) {
            stack.addLast(s);
            enumerateCriticalPaths(s, totalDays, criticalNodes, succs, es, ef, stack, criticalPaths);
            stack.removeLast();
        }

        return new CriticalPathResult(null, projectId, triple.depVersion(), triple.planVersionId(),
                triple.scheduleStateVersion(), SnapshotStatus.VALID, AnalysisStatus.COMPUTED,
                totalDays, topo, criticalPaths, metrics, List.copyOf(pausedTaskIds),
                List.copyOf(pausedOnCritical), List.of(), blockingItems, computedAt);
    }

    private void enumerateCriticalPaths(long u, int totalDays, Set<Long> criticalNodes,
                                        Map<Long, List<Long>> succs, Map<Long, Integer> es, Map<Long, Integer> ef,
                                        Deque<Long> path, List<List<Long>> result) {
        if (result.size() >= MAX_CRITICAL_PATHS) return;
        List<Long> tightNext = new ArrayList<>();
        for (long v : succs.getOrDefault(u, List.of())) {
            if (criticalNodes.contains(v) && Objects.equals(ef.get(u), es.get(v))) {
                tightNext.add(v);
            }
        }
        if (tightNext.isEmpty()) {
            if (ef.get(u) == totalDays) {
                result.add(List.copyOf(path));
            }
            return;
        }
        for (long v : tightNext) {
            path.addLast(v);
            enumerateCriticalPaths(v, totalDays, criticalNodes, succs, es, ef, path, result);
            path.removeLast();
        }
    }

    /**
     * 优先使用正整数 plannedDays；未指定时按 WEEKDAY_MON_FRI 闭区间换算；绝不以 estHours 替代。
     */
    public static Integer resolveDurationDays(TaskNode task) {
        if (task.plannedDays() != null) {
            return task.plannedDays() > 0 ? task.plannedDays() : null;
        }
        LocalDate start = task.startDate();
        LocalDate due = task.dueDate();
        if (start == null || due == null || start.isAfter(due)) {
            return null;
        }
        int workdays = countWeekdaysInclusive(start, due);
        return workdays > 0 ? workdays : null;
    }

    public static int countWeekdaysInclusive(LocalDate start, LocalDate end) {
        int count = 0;
        LocalDate cur = start;
        while (!cur.isAfter(end)) {
            DayOfWeek dow = cur.getDayOfWeek();
            if (dow != DayOfWeek.SATURDAY && dow != DayOfWeek.SUNDAY) {
                count++;
            }
            cur = cur.plusDays(1);
        }
        return count;
    }
}
