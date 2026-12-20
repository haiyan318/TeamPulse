package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.example.teampulse.domain.Audit;

public interface AuditRepository {
    long insert(long projectId, Long teamId, String objectType, long objectId, String action,
                long operatorId, String beforeJson, String afterJson, String reason, LocalDateTime at);

    List<Audit.Entry> query(long projectId, Long teamId, String objectType, Long objectId, Long operatorId,
                            String action, LocalDateTime from, LocalDateTime to,
                            long offset, int limit);
}
