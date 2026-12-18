package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

public final class SchedulePlan {
    private SchedulePlan() {}

    public enum QueryMode { LATEST_AT_OR_BEFORE, FIRST_EFFECTIVE_WITHIN }
    public enum BaselineStatus { FOUND, MISSING }

    public record Item(long id, long planVersionId, long projectId, long taskId, String taskName,
                       LocalDate plannedStartDate, LocalDate plannedDueDate,
                       Integer plannedDays, BigDecimal estHoursSnapshot) {}

    public record Version(long id, long projectId, long versionNo, String calendarMode,
                          String changeReason, long createdBy, String createdByName,
                          LocalDateTime effectiveAt, List<Item> items) {}

    public record ResolvedBaseline(long projectId, long taskId, Long planVersionId, Long versionNo,
                                   LocalDateTime effectiveAt, LocalDate plannedStartDate,
                                   LocalDate plannedDueDate, Integer plannedDays,
                                   String calendarMode, String timezone, BaselineStatus baselineStatus) {}
}
