package org.example.teampulse.infrastructure;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import org.example.teampulse.domain.Audit;
import org.example.teampulse.repository.AuditRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAuditRepository implements AuditRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcAuditRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public long insert(long projectId, Long teamId, String objectType, long objectId, String action,
                       long operatorId, String beforeJson, String afterJson, String reason, LocalDateTime at) {
        return db.insert("""
                INSERT INTO audit_log(project_id,team_id,object_type,object_id,action,operator_id,
                    before_json,after_json,reason,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?)
                """, projectId, teamId, objectType, objectId, action, operatorId, beforeJson, afterJson,
                reason, at);
    }

    @Override
    public List<Audit.Entry> query(long projectId, Long teamId, String objectType, Long objectId,
                                   Long operatorId, String action, LocalDateTime from, LocalDateTime to,
                                   long offset, int limit) {
        StringBuilder sql = new StringBuilder("""
                SELECT l.*,u.username AS operator_name FROM audit_log l
                JOIN user_account u ON u.id=l.operator_id WHERE l.project_id=?
                """);
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        if (teamId != null) {
            sql.append(" AND l.team_id=?");
            args.add(teamId);
        }
        if (objectType != null) {
            sql.append(" AND l.object_type=?");
            args.add(objectType);
        }
        if (objectId != null) {
            sql.append(" AND l.object_id=?");
            args.add(objectId);
        }
        if (operatorId != null) {
            sql.append(" AND l.operator_id=?");
            args.add(operatorId);
        }
        if (action != null) {
            sql.append(" AND l.action=?");
            args.add(action);
        }
        if (from != null) {
            sql.append(" AND l.created_at>=?");
            args.add(from);
        }
        if (to != null) {
            sql.append(" AND l.created_at<=?");
            args.add(to);
        }
        sql.append(" ORDER BY l.created_at DESC,l.id DESC LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), (rs, i) -> new Audit.Entry(rs.getLong("id"), rs.getLong("project_id"),
                rs.getObject("team_id", Long.class), rs.getString("object_type"), rs.getLong("object_id"),
                rs.getString("action"), rs.getLong("operator_id"), rs.getString("operator_name"),
                rs.getString("before_json"), rs.getString("after_json"), rs.getString("reason"),
                rs.getObject("created_at", LocalDateTime.class)), args.toArray());
    }
}
