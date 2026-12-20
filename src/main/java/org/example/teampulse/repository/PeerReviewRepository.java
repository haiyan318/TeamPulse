package org.example.teampulse.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.example.teampulse.domain.PeerReview;

public interface PeerReviewRepository {
    long createCycle(long projectId, String name, LocalDateTime startAt, LocalDateTime endAt,
                     String teamIdsJson, String indicatorsJson, int scaleMin, int scaleMax,
                     int minValidReviews, String visibility, long actorId, LocalDateTime at);
    boolean openCycle(long projectId, long cycleId, String policyJson, String fingerprint);
    Optional<PeerReview.Cycle> findCycle(long projectId, long cycleId);
    List<PeerReview.Cycle> listCycles(long projectId);

    Optional<PeerReview.Receipt> receipt(long cycleId, long reviewerId, String requestKey);
    Optional<PeerReview.Submission> findSubmission(long cycleId, long reviewerId, long revieweeId);
    long insertSubmission(long cycleId, long projectId, long reviewerId, long revieweeId, String comment,
                          String requestKey, String payloadHash, LocalDateTime at,
                          Map<String, BigDecimal> scores);
    List<PeerReview.Submission> listByCycle(long cycleId);

    /** 成功回执：同 (project,operator,operation,requestKey) 返回固化响应；不存在返回空。 */
    Optional<String> writeReceipt(long projectId, long operatorId, String operation, String requestKey,
                                  String payloadHash, String responseJson, LocalDateTime at);

    /** 供 R13 汇总：按周期返回全部有效提交（含分值）。 */
    List<PeerReview.Submission> submissionsForCycle(long cycleId);
}
