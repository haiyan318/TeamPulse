package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

/** UC-13 申诉与补证：工单、不可变证据、处理记录与课程申诉策略。 */
public final class Appeal {
    private Appeal() {}

    public enum Status { PENDING, PROCESSING, NEEDS_INFO, ACCEPTED, REJECTED }

    public enum DisputeType { OVERALL, INDICATOR }

    public enum EvidenceKind { TEXT, LINK, FILE }

    public enum HandleAction {
        SUBMIT, ACCEPT, REQUEST_INFO, SUPPLEMENT, ACCEPT_APPEAL, REJECT_APPEAL
    }

    /** 课程申诉策略。窗口自原结果最近一次发布时点起算。 */
    public record Policy(
            long projectId, int appealWindowDays, String policyRef,
            String contactName, String contactEntry,
            Long updatedBy, LocalDateTime updatedAt) {}

    /** 工单数据库行。 */
    public record Row(
            long id, long projectId, long cycleId, long originalResultId, long memberId,
            long applicantAccountId, String applicantName, String disputeKey,
            DisputeType disputeType, String indicatorCode, String reason,
            String policyRef, int appealWindowDays, String contactName, String contactEntry,
            Status status, long statusVersion,
            String requiredMaterials, LocalDateTime supplementDueAt,
            Long acceptedBaseResultId, Long latestAppealRevisionId, Long publishedAppealResultId,
            LocalDateTime createdAt, LocalDateTime updatedAt) {}

    /** 不可变证据；FILE 类型由文件存储保存，其他类型仅保存文本或链接。 */
    public record Evidence(
            long id, long appealId, Long handleId, EvidenceKind kind, String title, String content,
            String linkUrl, String storageKey, String fileName, String contentType,
            Long fileSize, String fileSha256, long submittedBy, String submittedByName,
            LocalDateTime submittedAt) {}

    /** 只追加的处理记录。statusVersion 为该动作完成后的工单版本。 */
    public record Handle(
            long id, long appealId, HandleAction action, Status fromStatus, Status toStatus,
            String comment, String requiredMaterials, long statusVersion,
            long operatorId, String operatorName, LocalDateTime createdAt) {}

    /** 结果摘要，供申诉详情与原版/修正版对照。 */
    public record ResultSummary(
            long resultId, long versionNo, String status, BigDecimal displayScore,
            LocalDateTime publishedAt, LocalDateTime createdAt) {}

    /** 补证或裁决时的分项调整。 */
    public record Adjustment(String indicatorCode, BigDecimal newScore, String reason) {}

    /** 既往已接受结论的一条分项差异，供 REBASE 逐条确认时展示。 */
    public record PriorAdjustment(String indicatorCode, BigDecimal oldScore, BigDecimal newScore, String reason) {}

    /** 当前工作版累计结论中的一条申诉修正记录。 */
    public record PriorResolution(long appealId, Long handleId, Long resultId, String status, String reason,
                                  String createdAt, List<PriorAdjustment> adjustments) {}

    /** REBASE 时对一条既往结论的显式处置。 */
    public record RebaseDecision(Long appealId, String decision) {}

    /** 申请人/教师详情；教师额外看到当前工作基线与受理、裁决入口。 */
    public record View(
            long id, long projectId, long cycleId, long originalResultId, long memberId,
            String applicantName, String disputeKey, DisputeType disputeType,
            String indicatorCode, String reason, String policyRef, Status status,
            long statusVersion, String requiredMaterials, LocalDateTime supplementDueAt,
            LocalDateTime createdAt, LocalDateTime updatedAt,
            Long acceptedBaseResultId, Long latestAppealRevisionId, Long publishedAppealResultId,
            ResultSummary originalResult, ResultSummary latestAppealRevision,
            ResultSummary publishedAppealResult,
            Policy policy, boolean appealWindowOpen, LocalDateTime appealWindowEndsAt,
            List<Evidence> evidence, List<Handle> handles,
            List<PriorResolution> priorResolutions,
            boolean canSupplement, boolean canManage, boolean canDecide,
            Contribution.CurrentWork currentWork) {
        public View {
            if (priorResolutions == null) priorResolutions = List.of();
        }
    }

    /** 文件下载载荷。 */
    public record Download(String fileName, String contentType, byte[] bytes) {}
}
