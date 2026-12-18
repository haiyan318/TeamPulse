package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.example.teampulse.domain.ReviewRecord;

public interface ReviewRepository {
    List<ReviewRecord> listByTask(long taskId);
    long append(long taskId, long evidenceId, long evidenceVersion, ReviewRecord.Action action,
                long reviewerId, String comment, Integer qualityScore, long taskRowVersion, LocalDateTime at);
}
