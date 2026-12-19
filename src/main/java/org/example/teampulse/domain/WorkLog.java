package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record WorkLog(long id, long taskId, long authorId, String authorName, String content,
                      BigDecimal hoursSpent, String problems, String nextPlan, long currentVersion,
                      VerifyStatus verifyStatus, Long verifiedBy, String verifierName,
                      LocalDateTime verifiedAt, String verifyNote,
                      LocalDateTime createdAt, LocalDateTime updatedAt) {
    public enum VerifyStatus { PENDING, VERIFIED, INVALID }

    public record Receipt(long workLogId, String hash) {}

    public record Revision(long id, long workLogId, long versionNo, String content, BigDecimal hoursSpent,
                           String problems, String nextPlan, long editorId, String editorName,
                           LocalDateTime editedAt) {}

    public record Verification(long id, long workLogId, long workLogVersion, VerifyStatus status,
                               long verifierId, String verifierName, String note,
                               LocalDateTime verifiedAt) {}
}
