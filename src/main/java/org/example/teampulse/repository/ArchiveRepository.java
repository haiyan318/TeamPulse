package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Archive;

public interface ArchiveRepository {
    Optional<Archive.Record> active(long projectId);
    Optional<Archive.Record> latest(long projectId);
    long insert(Archive.Record record);
    boolean archiveProject(long projectId, long expectedVersion);
    boolean restoreProject(long projectId, long expectedVersion, String status);
    boolean release(long archiveId, long operatorId, LocalDateTime at, String reason);
    List<Archive.FileRef> evidenceFiles(long projectId);
    List<Archive.FileRef> appealFiles(long projectId);
    List<Archive.FileRef> reportFiles(long projectId);
}
