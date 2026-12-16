package org.example.teampulse.domain;

import java.time.LocalDateTime;

public record TaskStatusHistory(long id, TaskStatus fromStatus, TaskStatus toStatus, String reason,
                                long operatorId, String operator, LocalDateTime changedAt,
                                long rowVersion, Long evidenceId) {}
