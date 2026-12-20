package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** UC-12 贡献评价：规则版本、冻结输入、评价范围、结果版本与分项。 */
public record Contribution() {

    /** 六项指标码（顺序固定）。 */
    public static final List<String> INDICATORS = List.of(
            "TASK_COMPLETION", "ONTIME_COMPLETION", "VALID_RECORD",
            "EVIDENCE_QUALITY", "PEER_REVIEW", "TASK_DIFFICULTY");

    /** 候选算法版本：四维互评等权、量表 1～5 整数。 */
    public static final String ALGORITHM_P4_V1 = "P4_V1";
    public static final List<String> P4_V1_DIMENSIONS = List.of(
            "协作配合", "沟通响应", "成果质量", "责任承担");

    /** 评分规则版本。weights 为六项指标 0～1 权重，合计须为 1.0000。 */
    public record RuleVersion(
            long id, long projectId, long cycleId, long versionNo, String name,
            String algorithmVersion, String peerPolicyFingerprint, int minValidReviews,
            LocalDateTime dataCutoff, String paramsJson, String status,
            LocalDateTime effectiveAt, LocalDateTime expiresAt,
            Map<String, BigDecimal> weights, long createdBy, LocalDateTime createdAt) {
        public boolean isActive() { return "ACTIVE".equals(status); }
    }

    /** 冻结输入快照。factsJson 保存完整、不可变的评分输入事实。 */
    public record InputSnapshot(
            long id, long projectId, long cycleId, long ruleVersionId, long memberId,
            LocalDateTime dataCutoff, String algorithmVersion, String schemaVersion,
            String factsJson, LocalDateTime createdAt) {}

    /** 评价范围：每个项目/周期/成员关系维护当前工作结果指针。 */
    public record Scope(
            long projectId, long cycleId, long memberId,
            Long currentWorkResultId, long versionSeq) {}

    /** 结果状态。 */
    public enum ResultStatus { DATA_INSUFFICIENT, DRAFT, PUBLISHED, ARCHIVED }

    /** 分项计算状态：有效值 / 不适用 / 缺失。零分以 score=0 且 status=VALID 表示。 */
    public enum ScoreState { VALID, NOT_APPLICABLE, MISSING }

    /** 单项分值：保存未舍入输入、原始分子分母、状态、原因与权重。 */
    public record IndicatorScore(
            String indicatorCode, BigDecimal rawValue, BigDecimal score, BigDecimal weight,
            ScoreState state, String reason, String numerator, String denominator) {}

    /** 贡献结果版本。refScore 两位入库，displayScore 一位展示，数据不足时均空。 */
    public record Result(
            long id, long projectId, long cycleId, long memberId, long versionNo,
            long inputSnapshotId, ResultStatus status, BigDecimal refScore, BigDecimal displayScore,
            String reasonCode, LocalDateTime createdAt) {}

    /** 生成/试算响应。 */
    public record Generation(
            Result result, List<IndicatorScore> scores, boolean publishable, String hint) {}

    /** 发布记录。 */
    public record Publication(
            long resultId, long projectId, long cycleId, long memberId,
            long publisherId, LocalDateTime publishedAt) {}

    /** 本人结果查询视图（发布后可见）。 */
    public record MyResult(
            long resultId, long cycleId, long versionNo, BigDecimal displayScore,
            LocalDateTime publishedAt, List<IndicatorScore> scores) {}

    /** 已发布集合条目。 */
    public record PublicationEntry(
            long memberId, long resultId, long versionNo, BigDecimal displayScore,
            LocalDateTime publishedAt) {}

    /** 已发布集合视图，含稳定标识与分母。 */
    public record PublicationSet(
            String publicationSetId, long projectId, Long teamId, long cycleId,
            int denominator, List<PublicationEntry> entries, String sourceReadAt) {}

    // ===== 冻结评分输入事实（写入 input_snapshot.facts_json，一经写入只读） =====

    /** 单个责任任务的冻结事实。布尔来源完整；数值保留原始分子分母用于复算。 */
    public record TaskFact(
            long taskId, String name, int difficulty, long ownerId,
            String status, boolean completed, boolean onTime,
            boolean due, LocalDate plannedDueDate, String planVersion,
            boolean recordSourceComplete, boolean hasValidRecord,
            List<Integer> qualityScores, String note) {}

    /** 互评冻结事实：完整有效评价份数、各维度均值、每位评价者四维均值（用于等权合成）、是否兼容 P4_V1。 */
    public record PeerFact(
            int validCount, int requiredCount, boolean sufficient,
            Map<String, BigDecimal> averages, List<BigDecimal> reviewerMeans, boolean compatible) {}

    /** 完整评分输入事实。 */
    public record Facts(
            long memberId, long accountId, String username,
            LocalDateTime cycleStart, LocalDateTime cycleEnd, LocalDateTime dataCutoff,
            String zoneId, String algorithmVersion,
            List<TaskFact> tasks, PeerFact peer) {}
}
