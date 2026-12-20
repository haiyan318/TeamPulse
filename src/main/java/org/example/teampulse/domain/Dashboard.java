package org.example.teampulse.domain;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** UC-10 进度看板：统计快照、六状态计数与下钻明细。 */
public record Dashboard() {
    public static final List<TaskStatus> STATUSES = List.of(TaskStatus.values());

    /** 统计范围：scopeKey = ALL 或 team:<id>。 */
    public record Snapshot(long id, long projectId, String scopeKey, Long teamId,
                           long depVersion, long planVersionId, long scheduleStateVersion,
                           Map<String, Long> counts, int activeTotal, java.math.BigDecimal completionRate,
                           LocalDateTime computedAt) {
        public boolean isFresh(long dep, long plan, long state, LocalDateTime at, long ttlMinutes) {
            return depVersion == dep && planVersionId == plan && scheduleStateVersion == state
                    && computedAt != null && !at.isBefore(computedAt)
                    && java.time.Duration.between(computedAt, at).toMinutes() < ttlMinutes;
        }
    }

    /** 看板总览。completionRate 为 null 表示无有效任务（不适用）。 */
    public record Overview(long projectId, Long teamId, String scopeKey,
                           Map<String, Long> counts, int activeTotal, int doneCount, int cancelledCount,
                           java.math.BigDecimal completionRate, LocalDateTime evaluatedAt,
                           boolean refreshed, List<String> dataHints) {}

    /** 下钻明细条目。 */
    public record DetailItem(long taskId, String name, TaskStatus status, Long ownerId, String ownerName,
                             Long teamId, String teamName, java.time.LocalDate dueDate, Integer plannedDays) {}

    public record DetailPage(List<DetailItem> items, boolean hasMore, long total, int pageNum, int pageSize) {}
}
