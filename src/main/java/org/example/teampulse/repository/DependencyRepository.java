package org.example.teampulse.repository;

import java.time.LocalDateTime;
import java.util.List;
import org.example.teampulse.domain.TaskDependency;

public interface DependencyRepository {
    long depVersion(long projectId);
    long lockDepVersion(long projectId);
    long incrementDepVersion(long projectId);
    boolean compareAndIncrementDepVersion(long projectId, long expectedVersion);
    List<TaskDependency> listByProject(long projectId);
    List<TaskDependency> listByProjectForUpdate(long projectId);
    void insertEdge(long projectId, long preTaskId, long taskId, long createdBy, LocalDateTime at);
    int deleteEdge(long projectId, long preTaskId, long taskId);
    boolean allowCrossTeamRef(long projectId);
    void setAllowCrossTeamRef(long projectId, boolean allow, long actorId, LocalDateTime at);
    List<TaskDependency.TaskNode> projectTasks(long projectId);
}
