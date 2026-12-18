package org.example.teampulse.domain;

import java.time.LocalDateTime;

public record Evidence(long id, long taskId, long versionNo, long submitterId, String submitterName,
                       String title, String summary, Kind kind, String linkUrl,
                       String fileName, Long fileSize, String contentType, String fileSha256,
                       Status status, LocalDateTime createdAt, LocalDateTime submittedAt) {
    public enum Kind { FILE, LINK }
    public enum Status { DRAFT, SUBMITTED, APPROVED, REJECTED }
    public record Receipt(long evidenceId, String hash) {}
    public record StoredFile(String storageKey, String fileName, String contentType, long size, String sha256) {}
}
