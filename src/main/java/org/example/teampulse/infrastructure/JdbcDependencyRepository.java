package org.example.teampulse.infrastructure;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.example.teampulse.domain.TaskDependency;
import org.example.teampulse.domain.TaskStatus;
import org.example.teampulse.repository.DependencyRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDependencyRepository implements DependencyRepository {
    private final JdbcTemplate jdbc;

    JdbcDependencyRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long depVersion(long projectId) {
        Long v = jdbc.queryForObject("SELECT dep_version FROM project WHERE id=?", Long.class, projectId);
        return v == null ? 0L : v;
    }

    @Override
    public long lockDepVersion(long projectId) {
        Long v = jdbc.queryForObject("SELECT dep_version FROM project WHERE id=? FOR UPDATE", Long.class, projectId);
        return v == null ? 0L : v;
    }

    @Override
    public long incrementDepVersion(long projectId) {
        jdbc.update("UPDATE project SET dep_version = dep_version + 1 WHERE id=?", projectId);
        return depVersion(projectId);
    }

    @Override
    public boolean compareAndIncrementDepVersion(long projectId, long expectedVersion) {
        return jdbc.update("UPDATE project SET dep_version = dep_version + 1 WHERE id=? AND dep_version=?",
                projectId, expectedVersion) == 1;
    }

    @Override
    public List<TaskDependency> listByProject(long projectId) {
        return jdbc.query("""
                SELECT id, project_id, pre_task_id, task_id, created_by, created_at
                FROM task_dependency WHERE project_id=? ORDER BY task_id, pre_task_id
                """, (rs, i) -> new TaskDependency(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("pre_task_id"),
                rs.getLong("task_id"), rs.getLong("created_by"),
                rs.getObject("created_at", LocalDateTime.class)), projectId);
    }

    @Override
    public List<TaskDependency> listByProjectForUpdate(long projectId) {
        return jdbc.query("""
                SELECT id, project_id, pre_task_id, task_id, created_by, created_at
                FROM task_dependency WHERE project_id=? ORDER BY task_id, pre_task_id FOR UPDATE
                """, (rs, i) -> new TaskDependency(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("pre_task_id"),
                rs.getLong("task_id"), rs.getLong("created_by"),
                rs.getObject("created_at", LocalDateTime.class)), projectId);
    }

    @Override
    public void insertEdge(long projectId, long preTaskId, long taskId, long createdBy, LocalDateTime at) {
        jdbc.update("""
                INSERT INTO task_dependency(project_id, pre_task_id, task_id, created_by, created_at)
                VALUES (?,?,?,?,?)
                """, projectId, preTaskId, taskId, createdBy, at);
    }

    @Override
    public int deleteEdge(long projectId, long preTaskId, long taskId) {
        return jdbc.update("""
                DELETE FROM task_dependency WHERE project_id=? AND pre_task_id=? AND task_id=?
                """, projectId, preTaskId, taskId);
    }

    @Override
    public boolean allowCrossTeamRef(long projectId) {
        var rows = jdbc.query("SELECT allow_cross_team_ref FROM project_dependency_setting WHERE project_id=?",
                (rs, i) -> rs.getBoolean(1), projectId);
        return !rows.isEmpty() && Boolean.TRUE.equals(rows.getFirst());
    }

    @Override
    public void setAllowCrossTeamRef(long projectId, boolean allow, long actorId, LocalDateTime at) {
        int updated = jdbc.update("""
                UPDATE project_dependency_setting
                SET allow_cross_team_ref=?, updated_by=?, updated_at=? WHERE project_id=?
                """, allow, actorId, at, projectId);
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO project_dependency_setting(project_id, allow_cross_team_ref, updated_by, updated_at)
                    VALUES (?,?,?,?)
                    """, projectId, allow, actorId, at);
        }
    }

    @Override
    public List<TaskDependency.TaskNode> projectTasks(long projectId) {
        return jdbc.query("""
                SELECT t.id, t.project_id, t.team_id, t.name, t.status,
                       t.start_date, t.due_date, t.planned_days, t.est_hours,
                       t.owner_id, u.username AS owner_name, t.row_version
                FROM task t
                JOIN membership m ON m.id = t.owner_id
                JOIN user_account u ON u.id = m.account_id
                WHERE t.project_id=?
                ORDER BY t.id
                """, (rs, i) -> new TaskDependency.TaskNode(
                rs.getLong("id"), rs.getLong("project_id"), rs.getLong("team_id"),
                rs.getString("name"), TaskStatus.valueOf(rs.getString("status")),
                rs.getObject("start_date", LocalDate.class), rs.getObject("due_date", LocalDate.class),
                rs.getObject("planned_days", Integer.class), rs.getBigDecimal("est_hours"),
                rs.getLong("owner_id"), rs.getString("owner_name"), rs.getLong("row_version")), projectId);
    }
}
