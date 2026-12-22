package org.example.teampulse.domain;

import java.time.LocalDateTime;
import java.util.List;

/** UC-15 审计查询：按项目、对象、操作者、动作和时间读取变更前后值。 */
public final class Audit {
    private Audit() {}

    public record Entry(
            long id, long projectId, Long teamId, String objectType, long objectId,
            String action, long operatorId, String operatorName,
            String beforeJson, String afterJson, String reason, LocalDateTime createdAt) {}

    public record Page(List<Entry> items, boolean hasMore) {}

    public record Query(Long teamId, String objectType, Long objectId, Long operatorId, String action,
                        LocalDateTime from, LocalDateTime to, Integer pageNum, Integer pageSize) {}
}
