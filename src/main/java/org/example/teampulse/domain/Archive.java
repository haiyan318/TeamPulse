package org.example.teampulse.domain;

import java.time.LocalDateTime;
import java.util.List;

/** UC-15 归档记录、未结申诉与完整性检查。 */
public final class Archive {
    private Archive() {}

    public record Record(
            long id, long projectId, String previousStatus, String reason, String integrityJson,
            long archivedBy, String archivedByName, LocalDateTime archivedAt,
            Long releasedBy, String releasedByName, LocalDateTime releasedAt, String releaseReason) {}

    public record UnresolvedAppeal(long appealId, long memberId, String applicantName,
                                   String disputeKey, String status, long statusVersion) {}

    public record Integrity(long projectId, List<String> missing, int evidenceFiles, int appealFiles,
                            int reportFiles, LocalDateTime checkedAt) {}

    public record StatusView(boolean archived, Record latest, List<UnresolvedAppeal> unresolvedAppeals,
                             boolean canArchive, boolean canRestore) {}

    public record FileRef(String kind, long id, String storageKey) {}
}
