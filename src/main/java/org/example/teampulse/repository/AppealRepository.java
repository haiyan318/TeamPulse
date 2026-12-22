package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Appeal;
import org.example.teampulse.domain.Contribution;

public interface AppealRepository {
    Optional<Appeal.Policy> policy(long projectId);
    void savePolicy(Appeal.Policy policy);
    String courseTeacherName(long projectId);

    long insertAppeal(Appeal.Row row);
    Optional<Appeal.Row> find(long projectId, long appealId);
    Optional<Appeal.Row> lock(long projectId, long appealId);
    Optional<Appeal.Row> findByDispute(long originalResultId, long memberId, String disputeKey);
    List<Appeal.Row> list(long projectId, Long cycleId, Long memberId, Appeal.Status status);
    List<Appeal.Row> unresolvedByProject(long projectId);

    long insertEvidence(long appealId, Appeal.Evidence evidence);
    List<Appeal.Evidence> evidence(long appealId);
    Optional<Appeal.Evidence> evidence(long projectId, long appealId, long evidenceId);

    long insertHandle(long appealId, Appeal.HandleAction action, Appeal.Status from, Appeal.Status to,
                      String comment, String requiredMaterials, long statusVersion,
                      long operatorId, LocalDateTime at);
    List<Appeal.Handle> handles(long appealId);

    boolean updateStatus(long appealId, long expectedVersion, Appeal.Status next,
                         String requiredMaterials, LocalDateTime supplementDueAt, LocalDateTime at);
    boolean decide(long appealId, long expectedVersion, Appeal.Status next,
                   Long acceptedBaseResultId, Long latestAppealRevisionId, LocalDateTime at);
    List<Long> revisionAppeals(long projectId, long cycleId, long memberId, List<Long> resultIds);
    void markPublished(long projectId, long cycleId, long memberId, List<Long> appeals, long resultId);
    Optional<Contribution.Result> currentWorkResult(long projectId, long cycleId, long memberId);
}
