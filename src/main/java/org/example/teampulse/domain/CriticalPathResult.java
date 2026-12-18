package org.example.teampulse.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record CriticalPathResult(Long snapshotId, long projectId, long depVersion, long planVersionId,
                                 long scheduleStateVersion, SnapshotStatus snapshotStatus,
                                 AnalysisStatus analysisStatus, Integer totalDays,
                                 List<Long> topoOrder, List<List<Long>> criticalPaths,
                                 Map<Long, NodeMetric> nodeMetrics, List<Long> pausedTaskIds,
                                 List<Long> pausedOnCritical, List<Long> missingPlanTaskIds,
                                 List<TaskDependency.BlockingInfo> blockingItems,
                                 LocalDateTime computedAt) {
    public enum SnapshotStatus { VALID, EXPIRED, PENDING_REFRESH }
    public enum AnalysisStatus { COMPUTED, MISSING_PLAN, NO_ACTIVE_TASKS, PENDING_REFRESH }

    public record NodeMetric(long taskId, int durationDays, int es, int ef, int ls, int lf,
                             int tf, int ff, boolean critical, boolean paused) {}
}
