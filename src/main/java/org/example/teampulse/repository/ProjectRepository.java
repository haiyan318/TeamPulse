package org.example.teampulse.repository;

import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Course;
import org.example.teampulse.domain.Project;

public interface ProjectRepository {
    List<Course> courses(long accountId, boolean teacher, long offset, int limit);
    Optional<Course> course(long id);
    long insertCourse(long teacherId, String name, String term);
    boolean updateCourse(long id, long version, String name, String term);
    List<Project> projects(long courseId, long accountId, boolean teacher, long offset, int limit);
    Optional<Project> project(long id, boolean lock);
    boolean isParticipant(long accountId, long projectId);
    long save(Project project);
    void recordChange(long operatorId, String action, long objectId, String detail);
}
