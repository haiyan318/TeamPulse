package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.teampulse.domain.RiskEvent;

public interface RiskRepository {
    Optional<RiskEvent.RuleConfig> latestRule(long projectId);
    List<RiskEvent.RuleConfig> listRules(long projectId);
    long createRule(long projectId, int upcomingDays, int staleDays, java.math.BigDecimal imbalanceRatio,
                    int minTasksForImbalance, long actorId, LocalDateTime at);

    List<RiskEvent> listByProject(long projectId, Long teamId, RiskEvent.Type type,
                                  RiskEvent.Status status, RiskEvent.Level level);
    Optional<RiskEvent> find(long projectId, long riskId);
    Optional<RiskEvent> findByKey(long projectId, RiskEvent.Type type, String fingerprint);

    long insertEvent(long projectId, long teamId, Long ruleVersionId, RiskEvent.Type type,
                     RiskEvent.Level level, String fingerprint, Long primaryTaskId,
                     List<Long> affectedTaskIds, String triggerRule,
                     Map<String, Object> evidence, String suggestion, LocalDateTime at);
    void updateEventEvidence(long riskId, Long ruleVersionId, RiskEvent.Level level, RiskEvent.Status status,
                             List<Long> affectedTaskIds, String triggerRule,
                             Map<String, Object> evidence, String suggestion, LocalDateTime at,
                             boolean appendHistory);
    void touchEvent(long riskId, LocalDateTime at);
    void resolveEvent(long riskId, LocalDateTime at);
    boolean handleEvent(long riskId, RiskEvent.Status before, RiskEvent.Status after,
                        String note, long operatorId, LocalDateTime at);

    List<RiskEvent.EvidenceSnapshot> evidenceHistory(long riskId);
    List<RiskEvent.HandlingRecord> handlingHistory(long riskId);

    Map<Long, LocalDateTime> latestValidWorkLogByProject(long projectId);
    Map<Long, LocalDateTime> latestInProgressStartByProject(long projectId);
}
