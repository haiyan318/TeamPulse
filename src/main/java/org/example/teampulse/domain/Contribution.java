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

    /** 冻结事实标记：无法恢复计划基线（不得用任务日期代替）。 */
    public static final String PLAN_HISTORY_MISSING = "PLAN_HISTORY_MISSING";
    /** 冻结事实标记：应评分对象缺少必需质量分。 */
    public static final String QUALITY_MISSING = "QUALITY_MISSING";
    /** 冻结事实标记：截止时无法确认任务分工历史。 */
    public static final String ASSIGNMENT_HISTORY_MISSING = "ASSIGNMENT_HISTORY_MISSING";
    /** 冻结事实标记：截止时无法确认任务状态历史。 */
    public static final String STATUS_HISTORY_MISSING = "STATUS_HISTORY_MISSING";
    /** 冻结事实标记：截止时的工作记录版本未被核对（待核对修订不得沿用旧结论）。 */
    public static final String VERIFICATION_VERSION_MISMATCH = "VERIFICATION_VERSION_MISMATCH";

    /**
     * D17：各算法版本必需的规则参数键。
     * 省略参数、空对象或只含无关键的对象一律拒绝生效。
     */
    public static final Map<String, List<String>> REQUIRED_PARAMS = Map.of(
            ALGORITHM_P4_V1, List.of("planAsOf", "dueBoundary", "qualityAggregation", "peerAggregation"));

    /** D17：各算法版本允许的参数取值。 */
    public static final Map<String, Map<String, List<String>>> ALLOWED_PARAM_VALUES = Map.of(
            ALGORITHM_P4_V1, Map.of(
                    "planAsOf", List.of("CYCLE_START", "FIRST_IN_CYCLE"),
                    "dueBoundary", List.of("END_OF_DAY"),
                    "qualityAggregation", List.of("PER_TASK_EQUAL"),
                    "peerAggregation", List.of("PER_REVIEWER_EQUAL")));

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

    /** 生成/试算响应。currentWork 为当前工作版信息，与本次复核对象分开返回（D18）。 */
    public record Generation(
            Result result, List<IndicatorScore> scores, boolean publishable, String hint,
            CurrentWork currentWork) {

        public Generation(Result result, List<IndicatorScore> scores, boolean publishable, String hint) {
            this(result, scores, publishable, hint, null);
        }
    }

    /** 当前工作版指针快照：复核旧版本时用于对照，旧版不得呈现为可发布目标。 */
    public record CurrentWork(Long resultId, Long versionNo, ResultStatus status, boolean publishable) {}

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

    /** 已发布集合视图，含稳定标识、分母、覆盖率与教师当前工作状态统计。 */
    public record PublicationSet(
            String publicationSetId, long projectId, Long teamId, long cycleId,
            int denominator, List<PublicationEntry> entries, String sourceReadAt,
            BigDecimal coverageRate, Map<String, Integer> statistics) {

        public PublicationSet(String publicationSetId, long projectId, Long teamId, long cycleId,
                              int denominator, List<PublicationEntry> entries, String sourceReadAt) {
            this(publicationSetId, projectId, teamId, cycleId, denominator, entries, sourceReadAt, null, Map.of());
        }
    }

    /** 聚合口径版本：报告引用必须记录取数聚合逻辑版本，供 FIXED 重读比对。 */
    public static final String AGGREGATION_VERSION = "AGG_V1";

    /** D20：引用中的逐人结果依据，含该结果实际所用的规则版本与数据截止。 */
    public record MemberResult(
            long memberId, long resultId, long versionNo, BigDecimal displayScore,
            LocalDateTime publishedAt, long ruleVersionId, LocalDateTime dataCutoff,
            String algorithmVersion) {}

    /**
     * 受控报告引用：报告取数返回的固定引用，供按 reportId 做 FIXED 重读（D20）。
     * 必须携带同一读视图的完整汇总：原范围标识、逐人结果清单、分母成员、聚合版本与取数时点。
     */
    public record FixedReference(
            String reportId, String mode, long projectId, Long teamId, long cycleId,
            String scopeKey, int denominator, List<Long> denominatorMemberIds,
            List<MemberResult> results,
            long resultId, long versionNo,
            long ruleVersionId, String algorithmVersion, Map<String, BigDecimal> weights,
            String paramsJson, String publicationSetId, String aggregationVersion,
            String sourceReadAt, String fixedAt) {}

    /** FIXED 重读结果：原范围、分母、版本、配置与重新授权标记。 */
    public record FixedReport(
            FixedReference reference, List<PublicationEntry> entries, boolean reauthorized,
            String readAt) {}

    // ===== 冻结评分输入事实（写入 input_snapshot.facts_json，一经写入只读） =====

    /** 单个责任任务的冻结事实。布尔来源完整；数值保留原始分子分母用于复算。 */
    public record TaskFact(
            long taskId, String name, int difficulty, long ownerId,
            String status, boolean completed, boolean onTime,
            boolean due, LocalDate plannedDueDate, String planVersion,
            boolean recordSourceComplete, boolean hasValidRecord,
            List<Integer> qualityScores, String note) {

        /** 计划基线无法恢复（不得退回任务日期）。 */
        public boolean planHistoryMissing() {
            return note != null && note.contains(PLAN_HISTORY_MISSING);
        }

        /** 应评分对象缺少必需质量分。 */
        public boolean qualityMissing() {
            return note != null && note.contains(QUALITY_MISSING);
        }
    }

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
