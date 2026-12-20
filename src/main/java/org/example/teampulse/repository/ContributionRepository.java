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
    /** 激活规则：同一项目+周期同一时点最多一套有效规则，旧版原子失效并保留历史。 */
    boolean activateRule(long projectId, long ruleId, LocalDateTime at);
    long nextRuleVersion(long projectId);

    /** 冻结的互评汇总：某成员某周期的完整有效评价份数、各维度均值（不按时间过滤）。 */
    PeerAggregate peerAggregate(long cycleId, long revieweeId, int indicatorCount);

    /** 冻结的互评汇总：仅计入 submittedAt <= cutoff 的提交。 */
    PeerAggregate peerAggregate(long cycleId, long revieweeId, int indicatorCount, LocalDateTime cutoff);

    /** 采集评分输入事实（JSON），由服务层写入快照。 */
    String collectFacts(long projectId, long cycleId, long memberId, LocalDateTime cycleStart,
                        LocalDateTime dataCutoff, Contribution.RuleVersion rule);

    long saveSnapshot(Contribution.InputSnapshot snapshot);
    Optional<Contribution.InputSnapshot> snapshot(long snapshotId);
    Optional<Contribution.InputSnapshot> findSnapshot(long projectId, long cycleId, long ruleVersionId,
                                                      long memberId, LocalDateTime dataCutoff);

    /**
     * validCount 完整有效提交数；averages 为展示用维度均值；reviewerMeans 为每位评价者的四维等权均值；
     * integral 表示所有原始分均为整数（P4_V1 整数策略要求）。
     */
    record PeerAggregate(int validCount, Map<String, BigDecimal> averages,
                         List<BigDecimal> reviewerMeans, boolean integral) {}
}
