package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** UC-11 组内互评：周期、冻结策略、提交与回执。 */
public record PeerReview() {

    /** 互评周期。indicators 为有序维度码列表，policy 为开放时冻结的配置 JSON。 */
    public record Cycle(long id, long projectId, String name, LocalDateTime startAt, LocalDateTime endAt,
                        Status status, List<Long> teamIds, List<String> indicators,
                        int scaleMin, int scaleMax, int minValidReviews, String visibility,
                        String policyJson, String policyFingerprint, long createdBy, LocalDateTime createdAt) {
        public enum Status { DRAFT, OPEN, CLOSED }
        public boolean isOpen(LocalDateTime at) {
            return status == Status.OPEN && !at.isBefore(startAt) && at.isBefore(endAt);
        }
    }

    /** 一次完整提交头 + 维度分值。reviewer/reviewee 为 membership.id。 */
    public record Submission(long id, long cycleId, long projectId, long reviewerId, long revieweeId,
                             String comment, String requestKey, String payloadHash, LocalDateTime submittedAt,
                             Map<String, BigDecimal> scores) {}

    /** 幂等写入回执。 */
    public record Receipt(long submissionId, long cycleId, String status, LocalDateTime submittedAt) {}
}
