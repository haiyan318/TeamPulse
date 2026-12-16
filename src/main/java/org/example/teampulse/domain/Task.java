package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record Task(long id, long projectId, long teamId, TaskStatus status, long rowVersion,
                   Details details, List<Assignment> assignments) {
    public record Details(String name, String description, int priority, int difficulty, BigDecimal estHours,
                          LocalDate startDate, LocalDate dueDate, Integer plannedDays) {
        public boolean samePlan(Details other) {
            return startDate.equals(other.startDate) && dueDate.equals(other.dueDate)
                    && estHours.compareTo(other.estHours) == 0
                    && java.util.Objects.equals(plannedDays, other.plannedDays);
        }
    }
    public record Assignment(long memberId, boolean main, String username) {}
    public record Receipt(long taskId, String hash) {}
}
