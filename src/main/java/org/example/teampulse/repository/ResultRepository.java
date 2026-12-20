package org.example.teampulse.repository;

import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Contribution;

public interface ResultRepository {
    Contribution.Scope scope(long projectId, long cycleId, long memberId);
    void ensureScope(long projectId, long cycleId, long memberId);
    long nextVersion(long projectId, long cycleId, long memberId);
    long saveResult(Contribution.Result result, List<Contribution.IndicatorScore> scores, long createdBy);
    void updateWorkPointer(long projectId, long cycleId, long memberId, long resultId);
    Optional<Contribution.Result> result(long resultId);
    List<Contribution.IndicatorScore> scores(long resultId);
    List<Contribution.Result> resultsFor(long projectId, long cycleId, long memberId);

    /** 幂等回执：同键同载荷返回首次响应，异载荷由调用方判冲突。 */
    Optional<String> receipt(long projectId, long operatorId, String operation, String requestKey);
    Optional<String[]> receiptPayload(long projectId, long operatorId, String operation, String requestKey);
    void writeReceipt(long projectId, long operatorId, String operation, String requestKey,
                      String payloadHash, String responseJson, java.time.LocalDateTime at);
    /** 生成结果总量（用于统计与测试）。 */
    long countResults();
}