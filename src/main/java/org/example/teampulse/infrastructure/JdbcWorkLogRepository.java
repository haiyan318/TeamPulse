package org.example.teampulse.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.WorkLog;
import org.example.teampulse.repository.WorkLogRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class JdbcWorkLogRepository implements WorkLogRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcWorkLogRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    private static final RowMapper<WorkLog> LOG = (rs, i) -> new WorkLog(
            rs.getLong("id"), rs.getLong("task_id"), rs.getLong("author_id"), rs.getString("author_name"),
            rs.getString("content"), rs.getBigDecimal("hours_spent"), rs.getString("problems"),
            rs.getString("next_plan"), rs.getLong("current_version"),
            WorkLog.VerifyStatus.valueOf(rs.getString("verify_status")),
            rs.getObject("verified_by", Long.class), rs.getString("verifier_name"),
            rs.getObject("verified_at", LocalDateTime.class), rs.getString("verify_note"),
            rs.getObject("created_at", LocalDateTime.class), rs.getObject("updated_at", LocalDateTime.class));

    private static final String SELECT = """
            SELECT w.*, a.username AS author_name, v.username AS verifier_name
            FROM work_log w
            JOIN user_account a ON a.id = w.author_id
            LEFT JOIN user_account v ON v.id = w.verified_by
            """;

    @Override
    public List<WorkLog> listByTask(long taskId) {
        return jdbc.query(SELECT + " WHERE w.task_id=? ORDER BY w.created_at DESC, w.id DESC", LOG, taskId);
    }

    @Override
    public Optional<WorkLog> find(long taskId, long logId) {
        return jdbc.query(SELECT + " WHERE w.task_id=? AND w.id=?", LOG, taskId, logId).stream().findFirst();
    }

    @Override
    public Optional<WorkLog> findIdentical(long taskId, long authorId, String content, BigDecimal hoursSpent,
                                           String problems, String nextPlan) {
        return jdbc.query(SELECT + " WHERE w.task_id=? AND w.author_id=? AND w.hours_spent=? ORDER BY w.id DESC",
                        LOG, taskId, authorId, hoursSpent).stream()
                .filter(w -> w.content().equals(content)
                        && w.hoursSpent().compareTo(hoursSpent) == 0
                        && w.problems().equals(problems)
                        && w.nextPlan().equals(nextPlan))
                .findFirst();
    }

    @Override
    public long create(long taskId, long authorId, String content, BigDecimal hoursSpent, String problems,
                       String nextPlan, LocalDateTime at) {
        long id = db.insert("""
                INSERT INTO work_log(task_id,author_id,content,hours_spent,problems,next_plan,
                    current_version,verify_status,created_at,updated_at)
                VALUES (?,?,?,?,?,?,1,'PENDING',?,?)
                """, taskId, authorId, content, hoursSpent, problems, nextPlan, at, at);
        jdbc.update("""
                INSERT INTO work_log_revision(work_log_id,version_no,content,hours_spent,problems,next_plan,editor_id,edited_at)
                VALUES (?,1,?,?,?,?,?,?)
                """, id, content, hoursSpent, problems, nextPlan, authorId, at);
        return id;
    }

    @Override
    public boolean revise(long logId, long taskId, long expectedVersion, String content, BigDecimal hoursSpent,
                          String problems, String nextPlan, long editorId, LocalDateTime at) {
        int updated = jdbc.update("""
                UPDATE work_log
                SET content=?, hours_spent=?, problems=?, next_plan=?,
                    current_version=current_version+1, verify_status='PENDING',
                    verified_by=NULL, verified_at=NULL, verify_note='', updated_at=?
                WHERE id=? AND task_id=? AND current_version=?
                """, content, hoursSpent, problems, nextPlan, at, logId, taskId, expectedVersion);
        if (updated != 1) return false;
        jdbc.update("""
                INSERT INTO work_log_revision(work_log_id,version_no,content,hours_spent,problems,next_plan,editor_id,edited_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, logId, expectedVersion + 1, content, hoursSpent, problems, nextPlan, editorId, at);
        return true;
    }

    @Override
    public boolean verify(long logId, long taskId, long expectedVersion, WorkLog.VerifyStatus status,
                          long verifierId, String note, LocalDateTime at) {
        int updated = jdbc.update("""
                UPDATE work_log
                SET verify_status=?, verified_by=?, verified_at=?, verify_note=?
                WHERE id=? AND task_id=? AND current_version=?
                """, status.name(), verifierId, at, note, logId, taskId, expectedVersion);
        if (updated != 1) return false;
        jdbc.update("""
                INSERT INTO work_log_verification(work_log_id,work_log_version,status,verifier_id,note,verified_at)
                VALUES (?,?,?,?,?,?)
                """, logId, expectedVersion, status.name(), verifierId, note, at);
        return true;
    }

    @Override
    public List<WorkLog.Revision> revisions(long workLogId) {
        return jdbc.query("""
                SELECT r.*, u.username AS editor_name
                FROM work_log_revision r JOIN user_account u ON u.id = r.editor_id
                WHERE r.work_log_id=? ORDER BY r.version_no DESC
                """, (rs, i) -> new WorkLog.Revision(
                rs.getLong("id"), rs.getLong("work_log_id"), rs.getLong("version_no"),
                rs.getString("content"), rs.getBigDecimal("hours_spent"), rs.getString("problems"),
                rs.getString("next_plan"), rs.getLong("editor_id"), rs.getString("editor_name"),
                rs.getObject("edited_at", LocalDateTime.class)), workLogId);
    }

    @Override
    public List<WorkLog.Verification> verifications(long workLogId) {
        return jdbc.query("""
                SELECT v.*, u.username AS verifier_name
                FROM work_log_verification v JOIN user_account u ON u.id = v.verifier_id
                WHERE v.work_log_id=? ORDER BY v.verified_at DESC, v.id DESC
                """, (rs, i) -> new WorkLog.Verification(
                rs.getLong("id"), rs.getLong("work_log_id"), rs.getLong("work_log_version"),
                WorkLog.VerifyStatus.valueOf(rs.getString("status")),
                rs.getLong("verifier_id"), rs.getString("verifier_name"),
                rs.getString("note"), rs.getObject("verified_at", LocalDateTime.class)), workLogId);
    }

    @Override
    public Optional<LocalDateTime> latestValidUpdateAt(long taskId) {
        LocalDateTime latest = jdbc.queryForObject("""
                SELECT MAX(updated_at) FROM work_log
                WHERE task_id=? AND verify_status <> 'INVALID' AND TRIM(content) <> ''
                """, LocalDateTime.class, taskId);
        return Optional.ofNullable(latest);
    }
}
