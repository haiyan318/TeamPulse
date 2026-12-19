package org.example.teampulse.domain;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public record Task(long id, long projectId, long teamId, TaskStatus status, long rowVersion,
                   Details details, List<Assignment> assignments) {
    public long ownerId() {
        return assignments.stream().filter(Assignment::main).findFirst().orElseThrow().memberId();
    }

    public List<Long> retainedAssignments(long owner, Set<Long> activeMembers) {
        var members = new ArrayList<Long>();
        members.add(owner);
        for (var a : assignments) {
            if (!a.main() && a.memberId() != owner && activeMembers.contains(a.memberId())) {
                members.add(a.memberId());
            }
        }
        return members;
    }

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
