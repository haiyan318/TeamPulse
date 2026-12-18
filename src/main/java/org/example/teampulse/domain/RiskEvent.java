package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record RiskEvent(long id, long projectId, long teamId, Long ruleVersionId,
                        Type riskType, Level level, String fingerprint, Status status,
                        Long primaryTaskId, List<Long> affectedTaskIds, String triggerRule,
                        Map<String, Object> evidence, String suggestion,
                        LocalDateTime detectedAt, LocalDateTime updatedAt, LocalDateTime resolvedAt) {
    public enum Type { OVERDUE, UPCOMING, DEP_BLOCKED, STALE_UPDATE, IMBALANCE }
    public enum Level { LOW, MEDIUM, HIGH }
    public enum Status { OPEN, HANDLING, RESOLVED }

    public record RuleConfig(Long id, long projectId, long versionNo, int upcomingDays, int staleDays,
                             BigDecimal imbalanceRatio, int minTasksForImbalance,
                             Long createdBy, LocalDateTime createdAt) {
        public static RuleConfig defaults(long projectId) {
            return new RuleConfig(null, projectId, 0L, 3, 5, new BigDecimal("0.60"), 3, null, null);
        }
    }

    public record EvidenceSnapshot(long id, long riskEventId, Level level,
                                   Map<String, Object> evidence, List<Long> affectedTaskIds,
                                   LocalDateTime recordedAt) {}

    public record HandlingRecord(long id, long riskEventId, Status statusBefore, Status statusAfter,
                                 String actionNote, long operatorId, String operatorName,
                                 LocalDateTime handledAt) {}
}
