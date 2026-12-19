package org.example.teampulse.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.ReviewRecord;
import org.example.teampulse.repository.ReviewRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcReviewRepository implements ReviewRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcReviewRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public List<ReviewRecord> listByTask(long taskId) {
        return jdbc.query("""
                SELECT r.*, u.username AS reviewer_name
                FROM review_record r JOIN user_account u ON u.id = r.reviewer_id
                WHERE r.task_id=? ORDER BY r.created_at DESC, r.id DESC
                """, (rs, i) -> new ReviewRecord(
                rs.getLong("id"), rs.getLong("task_id"), rs.getLong("evidence_id"),
                rs.getLong("evidence_version"), ReviewRecord.Action.valueOf(rs.getString("action")),
                rs.getLong("reviewer_id"), rs.getString("reviewer_name"),
                rs.getString("comment"), rs.getObject("quality_score", Integer.class),
                rs.getLong("task_row_version"), rs.getObject("created_at", LocalDateTime.class)), taskId);
    }

    @Override
    public Optional<Long> latestSubmitterId(long evidenceId) {
        return jdbc.query("""
                SELECT reviewer_id FROM review_record
                WHERE evidence_id=? AND action='SUBMIT'
                ORDER BY created_at DESC, id DESC LIMIT 1
                """, (rs, i) -> rs.getLong(1), evidenceId).stream().findFirst();
    }

    @Override
    public long append(long taskId, long evidenceId, long evidenceVersion, ReviewRecord.Action action,
                       long reviewerId, String comment, Integer qualityScore, long taskRowVersion, LocalDateTime at) {
        return db.insert("""
                INSERT INTO review_record(task_id,evidence_id,evidence_version,action,
                    reviewer_id,comment,quality_score,task_row_version,created_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, taskId, evidenceId, evidenceVersion, action.name(),
                reviewerId, comment, qualityScore, taskRowVersion, at);
    }
}
