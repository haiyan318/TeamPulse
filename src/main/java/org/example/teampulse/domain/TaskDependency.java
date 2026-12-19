package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

public record TaskDependency(long id, long projectId, long preTaskId, long taskId,
                             long createdBy, LocalDateTime createdAt) {
    public record Edge(long preTaskId, long taskId) {}

    public enum BlockingReasonType { NONE, PRE_TASK_INCOMPLETE, PRE_TASK_CANCELLED }

    public record BlockingInfo(long taskId, boolean blocked, BlockingReasonType reasonType,
                               List<Long> blockingPreTaskIds, Map<Long, String> preTaskOwners,
                               List<Long> affectedDownstreamTaskIds, String reasonText) {}

    public record TaskNode(long id, long projectId, long teamId, String name, TaskStatus status,
                           LocalDate startDate, LocalDate dueDate, Integer plannedDays,
                           BigDecimal estHours, long ownerMemberId, String ownerName, long rowVersion) {}
}
