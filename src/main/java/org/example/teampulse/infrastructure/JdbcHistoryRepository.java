package org.example.teampulse.infrastructure;

import java.util.List;
import java.time.LocalDateTime;
import org.example.teampulse.domain.*;
import org.example.teampulse.repository.HistoryRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcHistoryRepository implements HistoryRepository {
    private final JdbcTemplate jdbc;

    JdbcHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<TaskStatusHistory> history(long taskId) {
        return jdbc.query("""
                SELECT h.*, u.username FROM task_status_history h JOIN user_account u ON u.id=h.operator_id
                WHERE h.task_id=? ORDER BY h.row_version DESC
                """, (rs, i) -> new TaskStatusHistory(rs.getLong("id"),
                rs.getString("from_status") == null ? null : TaskStatus.valueOf(rs.getString("from_status")),
                TaskStatus.valueOf(rs.getString("to_status")), rs.getString("reason"), rs.getLong("operator_id"),
                rs.getString("username"), rs.getObject("changed_at", LocalDateTime.class),
                rs.getLong("row_version"), rs.getObject("evidence_id", Long.class)), taskId);
    }

    public boolean blocked(long taskId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM task_dependency d JOIN task p ON p.id=d.pre_task_id
                    WHERE d.task_id=? AND p.status<>'DONE')
                """, Boolean.class, taskId));
    }

    public boolean transition(Task before, TaskStatus target, long operator, String reason, Long evidenceId) {
        if (jdbc.update("""
                UPDATE task SET status=?,row_version=row_version+1 WHERE id=? AND row_version=? AND status=?
                """, target.name(), before.id(), before.rowVersion(), before.status().name()) != 1) return false;
        jdbc.update("""
                INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,row_version,evidence_id)
                VALUES (?,?,?,?,?,?,?)
                """, before.id(), before.status().name(), target.name(), reason, operator, before.rowVersion()+1, evidenceId);
        jdbc.update("UPDATE project SET schedule_state_version=schedule_state_version+1 WHERE id=?", before.projectId());
        jdbc.update("UPDATE critical_path_snapshot SET snapshot_status='EXPIRED' WHERE project_id=? AND snapshot_status='VALID'", before.projectId());
        return true;
    }
}
