package org.example.teampulse.repository;

import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Contribution;

public interface ResultRepository {
    Contribution.Scope scope(long projectId, long cycleId, long memberId);
    void ensureScope(long projectId, long cycleId, long memberId);
    /** R17：在事务内锁定评价范围行，再锁工单，保证并发修正按同一基线串行。 */
    void lockScope(long projectId, long cycleId, long memberId);
    long nextVersion(long projectId, long cycleId, long memberId);
    long saveResult(Contribution.Result result, List<Contribution.IndicatorScore> scores, long createdBy);
    void updateWorkPointer(long projectId, long cycleId, long memberId, long resultId);
    /** R17：独立修正记录；append-only，指向被修正的工作版与累计结论。 */
    void saveRevision(long newResultId, long baseResultId, String mode, Long originAppealId,
                      long operatorId, String reason, String deltaJson, java.time.LocalDateTime at);
    /** 至少两层结果链的累计结论文本；无修正返回 null。 */
    String revisionDelta(long newResultId);
    /** 从指定结果沿 base_result_id 回溯，返回新到旧的结果标识链。 */
    List<Long> revisionChain(long resultId);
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

    /** 发布：结果须为 DRAFT；以主键唯一约束保证并发只成功一次。返回发布记录。 */
    boolean publish(long resultId, long projectId, long cycleId, long memberId, long publisherId, java.time.LocalDateTime at);
    Optional<Contribution.Publication> publication(long resultId);
    boolean markPublished(long resultId);
    /** 当前工作指针是否仍指向该结果（发布前复验）。 */
    boolean isCurrentWork(long projectId, long cycleId, long memberId, long resultId);
    /** 某周期已发布结果（按成员）。 */
    List<Contribution.Result> publishedResults(long projectId, long cycleId, Long teamId);
}