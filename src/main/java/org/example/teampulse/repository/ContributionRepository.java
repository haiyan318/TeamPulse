package org.example.teampulse.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.teampulse.domain.Contribution;

public interface ContributionRepository {
    long saveRule(Contribution.RuleVersion rule);
    Optional<Contribution.RuleVersion> rule(long projectId, long ruleId);
    List<Contribution.RuleVersion> rules(long projectId);
    boolean activateRule(long projectId, long ruleId);
    long nextRuleVersion(long projectId);

    /** 冻结的互评汇总：某成员某周期的完整有效评价份数、各维度均值。 */
    PeerAggregate peerAggregate(long cycleId, long revieweeId, int indicatorCount);

    /** 采集评分输入事实（JSON），由服务层写入快照。 */
    String collectFacts(long projectId, long cycleId, long memberId, LocalDateTime cycleStart,
                        LocalDateTime dataCutoff, String algorithmVersion);

    long saveSnapshot(Contribution.InputSnapshot snapshot);
    Optional<Contribution.InputSnapshot> snapshot(long snapshotId);

    record PeerAggregate(int validCount, Map<String, BigDecimal> averages) {}
}
