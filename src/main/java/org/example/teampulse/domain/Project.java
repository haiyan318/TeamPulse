package org.example.teampulse.domain;

import java.time.LocalDate;
import java.util.List;

public record Project(long id, long courseId, String name, String goal, LocalDate startDate,
                      LocalDate endDate, String status, long version, List<Milestone> milestones) {
    public record Milestone(String name, LocalDate dueDate) {}

    public boolean isEditable() {
        return "ACTIVE".equals(status);
    }
}
