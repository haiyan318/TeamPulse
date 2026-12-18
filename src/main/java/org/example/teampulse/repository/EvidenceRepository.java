package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Evidence;

public interface EvidenceRepository {
    List<Evidence> listByTask(long taskId);
    Optional<Evidence> find(long taskId, long evidenceId);
    Optional<String> storageKey(long taskId, long evidenceId);
    Optional<Evidence.Receipt> receipt(long taskId, long submitterId, String requestKey);
    long createLink(long taskId, long submitterId, String title, String summary, String linkUrl,
                    String requestKey, String requestHash, LocalDateTime at);
    long createFile(long taskId, long submitterId, String title, String summary, Evidence.StoredFile file,
                    String requestKey, String requestHash, LocalDateTime at);
    boolean updateStatus(long evidenceId, long taskId, Evidence.Status expected, Evidence.Status next,
                         LocalDateTime submittedAt);
    Optional<Evidence> latestSubmitted(long taskId);
}
