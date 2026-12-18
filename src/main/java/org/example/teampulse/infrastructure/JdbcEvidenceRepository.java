package org.example.teampulse.infrastructure;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Evidence;
import org.example.teampulse.repository.EvidenceRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
class JdbcEvidenceRepository implements EvidenceRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcEvidenceRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    private static final RowMapper<Evidence> ROW = (rs, i) -> new Evidence(
            rs.getLong("id"), rs.getLong("task_id"), rs.getLong("version_no"),
            rs.getLong("submitter_id"), rs.getString("submitter_name"),
            rs.getString("title"), rs.getString("summary"),
            Evidence.Kind.valueOf(rs.getString("kind")), rs.getString("link_url"),
            rs.getString("file_name"), rs.getObject("file_size", Long.class),
            rs.getString("content_type"), rs.getString("file_sha256"),
            Evidence.Status.valueOf(rs.getString("status")),
            rs.getObject("created_at", LocalDateTime.class),
            rs.getObject("submitted_at", LocalDateTime.class));

    private static final String SELECT = """
            SELECT e.*, u.username AS submitter_name
            FROM evidence e JOIN user_account u ON u.id = e.submitter_id
            """;

    @Override
    public List<Evidence> listByTask(long taskId) {
        return jdbc.query(SELECT + " WHERE e.task_id=? ORDER BY e.version_no DESC", ROW, taskId);
    }

    @Override
    public Optional<Evidence> find(long taskId, long evidenceId) {
        return jdbc.query(SELECT + " WHERE e.task_id=? AND e.id=?", ROW, taskId, evidenceId).stream().findFirst();
    }

    @Override
    public Optional<String> storageKey(long taskId, long evidenceId) {
        return jdbc.query("SELECT storage_key FROM evidence WHERE task_id=? AND id=? AND kind='FILE'",
                (rs, i) -> rs.getString(1), taskId, evidenceId).stream().findFirst();
    }

    @Override
    public Optional<Evidence.Receipt> receipt(long taskId, long submitterId, String requestKey) {
        return jdbc.query("SELECT id, request_hash FROM evidence WHERE task_id=? AND submitter_id=? AND request_key=?",
                (rs, i) -> new Evidence.Receipt(rs.getLong(1), rs.getString(2)),
                taskId, submitterId, requestKey).stream().findFirst();
    }

    private long nextVersion(long taskId) {
        return jdbc.queryForObject("SELECT COALESCE(MAX(version_no),0)+1 FROM evidence WHERE task_id=?",
                Long.class, taskId);
    }

    @Override
    public long createLink(long taskId, long submitterId, String title, String summary, String linkUrl,
                           String requestKey, String requestHash, LocalDateTime at) {
        long ver = nextVersion(taskId);
        return db.insert("""
                INSERT INTO evidence(task_id,version_no,submitter_id,title,summary,kind,link_url,
                    status,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,'LINK',?,'DRAFT',?,?,?)
                """, taskId, ver, submitterId, title, summary, linkUrl, requestKey, requestHash, at);
    }

    @Override
    public long createFile(long taskId, long submitterId, String title, String summary, Evidence.StoredFile file,
                           String requestKey, String requestHash, LocalDateTime at) {
        long ver = nextVersion(taskId);
        return db.insert("""
                INSERT INTO evidence(task_id,version_no,submitter_id,title,summary,kind,
                    file_name,storage_key,file_size,content_type,file_sha256,
                    status,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,'FILE',?,?,?,?,?,'DRAFT',?,?,?)
                """, taskId, ver, submitterId, title, summary, file.fileName(), file.storageKey(),
                file.size(), file.contentType(), file.sha256(), requestKey, requestHash, at);
    }

    @Override
    public boolean updateStatus(long evidenceId, long taskId, Evidence.Status expected, Evidence.Status next,
                                LocalDateTime submittedAt) {
        if (submittedAt != null) {
            return jdbc.update("""
                    UPDATE evidence SET status=?, submitted_at=? WHERE id=? AND task_id=? AND status=?
                    """, next.name(), submittedAt, evidenceId, taskId, expected.name()) == 1;
        }
        return jdbc.update("""
                UPDATE evidence SET status=? WHERE id=? AND task_id=? AND status=?
                """, next.name(), evidenceId, taskId, expected.name()) == 1;
    }

    @Override
    public Optional<Evidence> latestSubmitted(long taskId) {
        return jdbc.query(SELECT + " WHERE e.task_id=? AND e.status='SUBMITTED' ORDER BY e.version_no DESC LIMIT 1",
                ROW, taskId).stream().findFirst();
    }
}
