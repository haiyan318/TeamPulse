package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Task;

public interface TaskRepository {
    Optional<Task.Receipt> receipt(long teamId, long actor, String key);
    long create(long projectId, long teamId, long actor, String key, String hash, Task.Details details, long owner);
    boolean edit(long id, long teamId, long version, Task.Details details, long owner);
    void appendRevision(long projectId, long taskId, long actor, long revision, List<Long> members, int difficulty,
                        boolean created, boolean planChanged);
    List<Task> board(long teamId, long offset, int limit);
    Optional<Task> find(long teamId, long taskId);
    List<Long> openTaskIds(long teamId, long memberId);
    List<Long> participatingTaskIds(long teamId, long memberId);
    void reviseAssignments(Task task, List<Long> members, long actor);
    void ensureCurrentPlan(long projectId, long restoredTaskId, long actor);
    List<Task.Assignment> assignmentsAt(long teamId, long taskId, LocalDateTime cutoff);
}
