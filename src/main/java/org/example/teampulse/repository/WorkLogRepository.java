package org.example.teampulse.repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.WorkLog;

public interface WorkLogRepository {
    List<WorkLog> listByTask(long taskId);
    Optional<WorkLog> find(long taskId, long logId);
    Optional<WorkLog> findIdentical(long taskId, long authorId, String content, BigDecimal hoursSpent,
                                    String problems, String nextPlan);
    long create(long taskId, long authorId, String content, BigDecimal hoursSpent, String problems,
                String nextPlan, LocalDateTime at);
    boolean revise(long logId, long taskId, long expectedVersion, String content, BigDecimal hoursSpent,
                   String problems, String nextPlan, long editorId, LocalDateTime at);
    boolean verify(long logId, long taskId, long expectedVersion, WorkLog.VerifyStatus status,
                   long verifierId, String note, LocalDateTime at);
    List<WorkLog.Revision> revisions(long workLogId);
    List<WorkLog.Verification> verifications(long workLogId);
    Optional<LocalDateTime> latestValidUpdateAt(long taskId);
}
