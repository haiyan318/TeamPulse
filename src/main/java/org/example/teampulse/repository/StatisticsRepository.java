package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.teampulse.domain.Dashboard;
import org.example.teampulse.domain.TaskStatus;

public interface StatisticsRepository {
    Optional<Dashboard.Snapshot> findSnapshot(long projectId, String scopeKey,
                                              long depVersion, long planVersionId, long scheduleStateVersion);

    /** 写入或覆盖同一 (项目,范围,版本三元组) 的快照，返回快照 id。 */
    long upsertSnapshot(long projectId, String scopeKey, Long teamId,
                        long depVersion, long planVersionId, long scheduleStateVersion,
                        Map<String, Long> counts, int activeTotal, java.math.BigDecimal completionRate,
                        LocalDateTime at);

    /** 按范围与状态统计任务数，返回 status.name() -> 数量（含所有六状态，零值也列出）。 */
    Map<String, Long> countByStatus(long projectId, Long teamId, boolean crossTeam);

    /** 下钻：按范围与状态分页查询任务明细。 */
    List<Dashboard.DetailItem> detail(long projectId, Long teamId, boolean crossTeam,
                                      TaskStatus status, long offset, int limit);

    long countDetail(long projectId, Long teamId, boolean crossTeam, TaskStatus status);

    /** D09：同范围同时点的逾期 / 依赖阻塞 / 暂停明细。kind 取 OVERDUE / BLOCKED / PAUSED。 */
    List<Dashboard.AttentionItem> attention(long projectId, Long teamId, boolean crossTeam,
                                            String kind, LocalDateTime at);
}
