package org.example.teampulse.application.collaboration;

import java.util.*;
import org.example.teampulse.domain.TaskDependency;
import org.springframework.stereotype.Component;

/**
 * 图 3-32 «control»：Kahn 拓扑排序与下游受影响任务遍历。
 */
@Component
public class TopologicalSorter {

    public List<Long> sort(Collection<Long> nodeIds, Collection<TaskDependency.Edge> edges) {
        Map<Long, Integer> inDegree = new TreeMap<>();
        Map<Long, List<Long>> adj = new HashMap<>();
        for (long id : nodeIds) {
            inDegree.put(id, 0);
            adj.put(id, new ArrayList<>());
        }
        for (var e : edges) {
            if (inDegree.containsKey(e.preTaskId()) && inDegree.containsKey(e.taskId())) {
                adj.get(e.preTaskId()).add(e.taskId());
                inDegree.merge(e.taskId(), 1, Integer::sum);
            }
        }
        PriorityQueue<Long> ready = new PriorityQueue<>();
        for (var entry : inDegree.entrySet()) {
            if (entry.getValue() == 0) ready.add(entry.getKey());
        }
        List<Long> order = new ArrayList<>(nodeIds.size());
        while (!ready.isEmpty()) {
            long u = ready.poll();
            order.add(u);
            for (long v : adj.getOrDefault(u, List.of())) {
                int deg = inDegree.get(v) - 1;
                inDegree.put(v, deg);
                if (deg == 0) ready.add(v);
            }
        }
        if (order.size() != nodeIds.size()) {
            throw new IllegalStateException("依赖图存在未消除的环，无法拓扑排序");
        }
        return order;
    }

    public List<Long> reachableDownstream(long startTaskId, Collection<Long> activeNodes,
                                          Collection<TaskDependency.Edge> edges) {
        Set<Long> active = new HashSet<>(activeNodes);
        Map<Long, List<Long>> adj = new HashMap<>();
        for (var e : edges) {
            if (active.contains(e.preTaskId()) && active.contains(e.taskId())) {
                adj.computeIfAbsent(e.preTaskId(), k -> new ArrayList<>()).add(e.taskId());
            }
        }
        TreeSet<Long> result = new TreeSet<>();
        Deque<Long> queue = new ArrayDeque<>();
        if (active.contains(startTaskId)) {
            result.add(startTaskId);
            queue.add(startTaskId);
        }
        while (!queue.isEmpty()) {
            long u = queue.poll();
            for (long v : adj.getOrDefault(u, List.of())) {
                if (result.add(v)) queue.add(v);
            }
        }
        return List.copyOf(result);
    }
}
