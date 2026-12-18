package org.example.teampulse.domain;

import java.time.LocalDateTime;

public record ReviewRecord(long id, long taskId, long evidenceId, long evidenceVersion, Action action,
                           long reviewerId, String reviewerName, String comment, Integer qualityScore,
                           long taskRowVersion, LocalDateTime createdAt) {
    public enum Action { SUBMIT, APPROVE, REJECT, REOPEN }
}
