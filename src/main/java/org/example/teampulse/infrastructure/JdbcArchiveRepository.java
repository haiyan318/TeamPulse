package org.example.teampulse.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.example.teampulse.domain.Archive;
import org.example.teampulse.repository.ArchiveRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcArchiveRepository implements ArchiveRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcArchiveRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public Optional<Archive.Record> active(long projectId) {
        return jdbc.query("""
                SELECT a.*,au.username AS archived_by_name,ru.username AS released_by_name
                FROM archive_record a JOIN user_account au ON au.id=a.archived_by
                LEFT JOIN user_account ru ON ru.id=a.released_by
                WHERE a.project_id=? AND a.released_at IS NULL ORDER BY a.id DESC LIMIT 1
                """, (rs, i) -> mapRecord(rs), projectId).stream().findFirst();
    }

    @Override
    public Optional<Archive.Record> latest(long projectId) {
        return jdbc.query("""
                SELECT a.*,au.username AS archived_by_name,ru.username AS released_by_name
                FROM archive_record a JOIN user_account au ON au.id=a.archived_by
                LEFT JOIN user_account ru ON ru.id=a.released_by
                WHERE a.project_id=? ORDER BY a.id DESC LIMIT 1
                """, (rs, i) -> mapRecord(rs), projectId).stream().findFirst();
    }

    @Override
    public long insert(Archive.Record r) {
        return db.insert("""
                INSERT INTO archive_record(project_id,previous_status,reason,integrity_json,archived_by,archived_at)
                VALUES (?,?,?,?,?,?)
                """, r.projectId(), r.previousStatus(), r.reason(), r.integrityJson(), r.archivedBy(),
                r.archivedAt());
    }

    @Override
    public boolean archiveProject(long projectId, long expectedVersion) {
        return jdbc.update("""
                UPDATE project SET status='CLOSED',version=version+1
                WHERE id=? AND version=? AND status IN ('ACTIVE','CLOSED')
                """, projectId, expectedVersion) == 1;
    }

    @Override
    public boolean restoreProject(long projectId, long expectedVersion, String status) {
        return jdbc.update("""
                UPDATE project SET status=?,version=version+1 WHERE id=? AND version=? AND status='CLOSED'
                """, status, projectId, expectedVersion) == 1;
    }

    @Override
    public boolean release(long archiveId, long operatorId, LocalDateTime at, String reason) {
        return jdbc.update("""
                UPDATE archive_record SET released_by=?,released_at=?,release_reason=?
                WHERE id=? AND released_at IS NULL
                """, operatorId, at, reason, archiveId) == 1;
    }

    @Override
    public List<Archive.FileRef> evidenceFiles(long projectId) {
        return jdbc.query("""
                SELECT e.id,e.storage_key FROM evidence e JOIN task t ON t.id=e.task_id
                WHERE t.project_id=? AND e.kind='FILE'
                """, (rs, i) -> new Archive.FileRef("EVIDENCE", rs.getLong("id"), rs.getString("storage_key")),
                projectId);
    }

    @Override
    public List<Archive.FileRef> appealFiles(long projectId) {
        return jdbc.query("""
                SELECT ae.id,ae.storage_key FROM appeal_evidence ae JOIN appeal a ON a.id=ae.appeal_id
                WHERE a.project_id=? AND ae.kind='FILE'
                """, (rs, i) -> new Archive.FileRef("APPEAL_EVIDENCE", rs.getLong("id"),
                rs.getString("storage_key")), projectId);
    }

    @Override
    public List<Archive.FileRef> reportFiles(long projectId) {
        return jdbc.query("""
                SELECT j.id,j.file_key FROM report_job j WHERE j.project_id=? AND j.status='SUCCEEDED'
                """, (rs, i) -> new Archive.FileRef("REPORT", rs.getLong("id"), rs.getString("file_key")),
                projectId);
    }

    private Archive.Record mapRecord(ResultSet rs) throws SQLException {
        return new Archive.Record(rs.getLong("id"), rs.getLong("project_id"), rs.getString("previous_status"),
                rs.getString("reason"), rs.getString("integrity_json"), rs.getLong("archived_by"),
                rs.getString("archived_by_name"), rs.getObject("archived_at", LocalDateTime.class),
                rs.getObject("released_by", Long.class), rs.getString("released_by_name"),
                rs.getObject("released_at", LocalDateTime.class), rs.getString("release_reason"));
    }
}
