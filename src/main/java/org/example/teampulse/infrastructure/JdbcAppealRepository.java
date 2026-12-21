package org.example.teampulse.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.example.teampulse.domain.Appeal;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.repository.AppealRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAppealRepository implements AppealRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcAppealRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public Optional<Appeal.Policy> policy(long projectId) {
        return jdbc.query("SELECT * FROM appeal_policy WHERE project_id=?", (rs, i) -> new Appeal.Policy(
                rs.getLong("project_id"), rs.getInt("appeal_window_days"), rs.getString("policy_ref"),
                rs.getString("contact_name"), rs.getString("contact_entry"),
                rs.getObject("updated_by", Long.class), rs.getObject("updated_at", LocalDateTime.class)),
                projectId).stream().findFirst();
    }

    @Override
    public void savePolicy(Appeal.Policy p) {
        int updated = jdbc.update("""
                UPDATE appeal_policy SET appeal_window_days=?,policy_ref=?,contact_name=?,contact_entry=?,
                    updated_by=?,updated_at=? WHERE project_id=?
                """, p.appealWindowDays(), p.policyRef(), p.contactName(), p.contactEntry(),
                p.updatedBy(), p.updatedAt(), p.projectId());
        if (updated == 0) {
            jdbc.update("""
                    INSERT INTO appeal_policy(project_id,appeal_window_days,policy_ref,contact_name,contact_entry,updated_by,updated_at)
                    VALUES (?,?,?,?,?,?,?)
                    """, p.projectId(), p.appealWindowDays(), p.policyRef(), p.contactName(),
                    p.contactEntry(), p.updatedBy(), p.updatedAt());
        }
    }

    @Override
    public String courseTeacherName(long projectId) {
        return jdbc.query("""
                SELECT u.username FROM project p JOIN course c ON c.id=p.course_id
                JOIN user_account u ON u.id=c.teacher_id WHERE p.id=?
                """, (rs, i) -> rs.getString(1), projectId).stream().findFirst().orElse("任课教师");
    }

    @Override
    public long insertAppeal(Appeal.Row row) {
        return db.insert("""
                INSERT INTO appeal(project_id,cycle_id,original_result_id,member_id,applicant_account_id,
                    dispute_key,dispute_type,indicator_code,reason,policy_ref,appeal_window_days,
                    contact_name,contact_entry,status,status_version,
                    required_materials,supplement_due_at,accepted_base_result_id,latest_appeal_revision_id,
                    published_appeal_result_id,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, row.projectId(), row.cycleId(), row.originalResultId(), row.memberId(),
                row.applicantAccountId(), row.disputeKey(), row.disputeType().name(), row.indicatorCode(),
                row.reason(), row.policyRef(), row.appealWindowDays(), row.contactName(), row.contactEntry(),
                row.status().name(), row.statusVersion(), row.requiredMaterials(), row.supplementDueAt(),
                row.acceptedBaseResultId(), row.latestAppealRevisionId(), row.publishedAppealResultId(),
                row.createdAt(), row.updatedAt());
    }

    @Override
    public Optional<Appeal.Row> find(long projectId, long appealId) {
        return jdbc.query(ROW_SELECT + " WHERE a.project_id=? AND a.id=?", (rs, i) -> mapRow(rs),
                projectId, appealId).stream().findFirst();
    }

    @Override
    public Optional<Appeal.Row> lock(long projectId, long appealId) {
        return jdbc.query(ROW_SELECT + " WHERE a.project_id=? AND a.id=? FOR UPDATE", (rs, i) -> mapRow(rs),
                projectId, appealId).stream().findFirst();
    }

    @Override
    public Optional<Appeal.Row> findByDispute(long originalResultId, long memberId, String disputeKey) {
        return jdbc.query(ROW_SELECT + " WHERE a.original_result_id=? AND a.member_id=? AND a.dispute_key=?",
                (rs, i) -> mapRow(rs), originalResultId, memberId, disputeKey).stream().findFirst();
    }

    @Override
    public List<Appeal.Row> list(long projectId, Long cycleId, Long memberId, Appeal.Status status) {
        StringBuilder sql = new StringBuilder(ROW_SELECT).append(" WHERE a.project_id=?");
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        if (cycleId != null) {
            sql.append(" AND a.cycle_id=?");
            args.add(cycleId);
        }
        if (memberId != null) {
            sql.append(" AND a.member_id=?");
            args.add(memberId);
        }
        if (status != null) {
            sql.append(" AND a.status=?");
            args.add(status.name());
        }
        sql.append(" ORDER BY a.id DESC");
        return jdbc.query(sql.toString(), (rs, i) -> mapRow(rs), args.toArray());
    }

    @Override
    public List<Appeal.Row> unresolvedByProject(long projectId) {
        return jdbc.query(ROW_SELECT + """
                 WHERE a.project_id=? AND a.status IN ('PENDING','PROCESSING','NEEDS_INFO')
                 ORDER BY a.id
                """, (rs, i) -> mapRow(rs), projectId);
    }

    @Override
    public long insertEvidence(long appealId, Appeal.Evidence e) {
        return db.insert("""
                INSERT INTO appeal_evidence(appeal_id,handle_id,kind,title,content,link_url,storage_key,
                    file_name,content_type,file_size,file_sha256,submitted_by,submitted_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, appealId, e.handleId(), e.kind().name(), e.title(), e.content(), e.linkUrl(),
                e.storageKey(), e.fileName(), e.contentType(), e.fileSize(), e.fileSha256(),
                e.submittedBy(), e.submittedAt());
    }

    @Override
    public List<Appeal.Evidence> evidence(long appealId) {
        return jdbc.query(EVIDENCE_SELECT + " WHERE e.appeal_id=? ORDER BY e.id", (rs, i) -> mapEvidence(rs), appealId);
    }

    @Override
    public Optional<Appeal.Evidence> evidence(long projectId, long appealId, long evidenceId) {
        return jdbc.query(EVIDENCE_SELECT + """
                 JOIN appeal a ON a.id=e.appeal_id
                 WHERE a.project_id=? AND a.id=? AND e.id=?
                """, (rs, i) -> mapEvidence(rs), projectId, appealId, evidenceId).stream().findFirst();
    }

    @Override
    public long insertHandle(long appealId, Appeal.HandleAction action, Appeal.Status from, Appeal.Status to,
                             String comment, String requiredMaterials, long statusVersion,
                             long operatorId, LocalDateTime at) {
        return db.insert("""
                INSERT INTO appeal_handle(appeal_id,action,from_status,to_status,comment,required_materials,
                    status_version,operator_id,created_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, appealId, action.name(), from.name(), to.name(), comment, requiredMaterials,
                statusVersion, operatorId, at);
    }

    @Override
    public List<Appeal.Handle> handles(long appealId) {
        return jdbc.query("""
                SELECT h.*,u.username FROM appeal_handle h JOIN user_account u ON u.id=h.operator_id
                WHERE h.appeal_id=? ORDER BY h.id
                """, (rs, i) -> new Appeal.Handle(rs.getLong("id"), rs.getLong("appeal_id"),
                Appeal.HandleAction.valueOf(rs.getString("action")), Appeal.Status.valueOf(rs.getString("from_status")),
                Appeal.Status.valueOf(rs.getString("to_status")), rs.getString("comment"),
                rs.getString("required_materials"), rs.getLong("status_version"), rs.getLong("operator_id"),
                rs.getString("username"), rs.getObject("created_at", LocalDateTime.class)), appealId);
    }

    @Override
    public boolean updateStatus(long appealId, long expectedVersion, Appeal.Status next,
                                String requiredMaterials, LocalDateTime supplementDueAt, LocalDateTime at) {
        return jdbc.update("""
                UPDATE appeal SET status=?,status_version=status_version+1,required_materials=?,
                    supplement_due_at=?,updated_at=? WHERE id=? AND status_version=?
                """, next.name(), requiredMaterials, supplementDueAt, at, appealId, expectedVersion) == 1;
    }

    @Override
    public boolean decide(long appealId, long expectedVersion, Appeal.Status next,
                          Long acceptedBaseResultId, Long latestAppealRevisionId, LocalDateTime at) {
        return jdbc.update("""
                UPDATE appeal SET status=?,status_version=status_version+1,
                    accepted_base_result_id=COALESCE(accepted_base_result_id,?),
                    latest_appeal_revision_id=?,updated_at=? WHERE id=? AND status_version=?
                """, next.name(), acceptedBaseResultId, latestAppealRevisionId, at, appealId, expectedVersion) == 1;
    }

    @Override
    public List<Long> revisionAppeals(long projectId, long cycleId, long memberId, List<Long> resultIds) {
        if (resultIds == null || resultIds.isEmpty()) return List.of();
        String placeholders = resultIds.stream().map(x -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>();
        args.add(projectId);
        args.add(cycleId);
        args.add(memberId);
        args.addAll(resultIds);
        return jdbc.query("SELECT id FROM appeal WHERE project_id=? AND cycle_id=? AND member_id=?"
                + " AND latest_appeal_revision_id IN (" + placeholders + ")", (rs, i) -> rs.getLong("id"),
                args.toArray());
    }

    @Override
    public void markPublished(long projectId, long cycleId, long memberId, List<Long> appeals, long resultId) {
        if (appeals == null || appeals.isEmpty()) return;
        String placeholders = appeals.stream().map(x -> "?").collect(Collectors.joining(","));
        List<Object> args = new ArrayList<>();
        args.add(resultId);
        args.add(projectId);
        args.add(cycleId);
        args.add(memberId);
        args.addAll(appeals);
        jdbc.update("UPDATE appeal SET published_appeal_result_id=? WHERE project_id=? AND cycle_id=? AND member_id=?"
                + " AND id IN (" + placeholders + ")", args.toArray());
    }

    @Override
    public Optional<Contribution.Result> currentWorkResult(long projectId, long cycleId, long memberId) {
        return jdbc.query("""
                SELECT r.* FROM evaluation_scope s JOIN contribution_result r ON r.id=s.current_work_result_id
                WHERE s.project_id=? AND s.cycle_id=? AND s.member_id=?
                """, (rs, i) -> new Contribution.Result(rs.getLong("id"), rs.getLong("project_id"),
                rs.getLong("cycle_id"), rs.getLong("member_id"), rs.getLong("version_no"),
                rs.getLong("input_snapshot_id"), Contribution.ResultStatus.valueOf(rs.getString("result_status")),
                rs.getBigDecimal("ref_score"), rs.getBigDecimal("display_score"), rs.getString("reason_code"),
                rs.getObject("created_at", LocalDateTime.class)), projectId, cycleId, memberId).stream().findFirst();
    }

    private static final String ROW_SELECT = """
            SELECT a.*,u.username AS applicant_name FROM appeal a
            JOIN user_account u ON u.id=a.applicant_account_id
            """;

    private Appeal.Row mapRow(ResultSet rs) throws SQLException {
        return new Appeal.Row(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("cycle_id"),
                rs.getLong("original_result_id"), rs.getLong("member_id"), rs.getLong("applicant_account_id"),
                rs.getString("applicant_name"), rs.getString("dispute_key"),
                Appeal.DisputeType.valueOf(rs.getString("dispute_type")), rs.getString("indicator_code"),
                rs.getString("reason"), rs.getString("policy_ref"), rs.getInt("appeal_window_days"),
                rs.getString("contact_name"), rs.getString("contact_entry"),
                Appeal.Status.valueOf(rs.getString("status")), rs.getLong("status_version"),
                rs.getString("required_materials"),
                rs.getObject("supplement_due_at", LocalDateTime.class),
                rs.getObject("accepted_base_result_id", Long.class),
                rs.getObject("latest_appeal_revision_id", Long.class),
                rs.getObject("published_appeal_result_id", Long.class),
                rs.getObject("created_at", LocalDateTime.class), rs.getObject("updated_at", LocalDateTime.class));
    }

    private static final String EVIDENCE_SELECT = """
            SELECT e.*,u.username AS submitted_by_name FROM appeal_evidence e
            JOIN user_account u ON u.id=e.submitted_by
            """;

    private Appeal.Evidence mapEvidence(ResultSet rs) throws SQLException {
        return new Appeal.Evidence(rs.getLong("id"), rs.getLong("appeal_id"),
                rs.getObject("handle_id", Long.class),
                Appeal.EvidenceKind.valueOf(rs.getString("kind")), rs.getString("title"), rs.getString("content"),
                rs.getString("link_url"), rs.getString("storage_key"), rs.getString("file_name"),
                rs.getString("content_type"), rs.getObject("file_size", Long.class), rs.getString("file_sha256"),
                rs.getLong("submitted_by"), rs.getString("submitted_by_name"),
                rs.getObject("submitted_at", LocalDateTime.class));
    }
}
