package org.example.teampulse.infrastructure;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.repository.ResultRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
class JdbcResultRepository implements ResultRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;

    JdbcResultRepository(CollaborationJdbc db) {
        this.db = db;
        this.jdbc = db.jdbc;
    }

    @Override
    public Contribution.Scope scope(long projectId, long cycleId, long memberId) {
        return jdbc.query("SELECT * FROM evaluation_scope WHERE project_id=? AND cycle_id=? AND member_id=?",
                (rs, i) -> mapScope(rs), projectId, cycleId, memberId).stream().findFirst()
                .orElseGet(() -> new Contribution.Scope(projectId, cycleId, memberId, null, 0));
    }

    @Override
    public void ensureScope(long projectId, long cycleId, long memberId) {
        jdbc.update("""
                INSERT INTO evaluation_scope(project_id,cycle_id,member_id,version_seq)
                SELECT ?,?,?,0 WHERE NOT EXISTS (
                    SELECT 1 FROM evaluation_scope WHERE project_id=? AND cycle_id=? AND member_id=?)
                """, projectId, cycleId, memberId, projectId, cycleId, memberId);
    }

    @Override
    public void lockScope(long projectId, long cycleId, long memberId) {
        ensureScope(projectId, cycleId, memberId);
        jdbc.query("SELECT * FROM evaluation_scope WHERE project_id=? AND cycle_id=? AND member_id=? FOR UPDATE",
                (rs, i) -> mapScope(rs), projectId, cycleId, memberId);
    }

    @Override
    public long nextVersion(long projectId, long cycleId, long memberId) {
        Long v = jdbc.queryForObject("""
                SELECT MAX(version_no) FROM contribution_result
                WHERE project_id=? AND cycle_id=? AND member_id=?
                """, Long.class, projectId, cycleId, memberId);
        return (v == null ? 0 : v) + 1;
    }

    @Override
    public long saveResult(Contribution.Result result, List<Contribution.IndicatorScore> scores, long createdBy) {
        long id = db.insert("""
                INSERT INTO contribution_result(project_id,cycle_id,member_id,version_no,input_snapshot_id,
                    result_status,ref_score,display_score,reason_code,created_by,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, result.projectId(), result.cycleId(), result.memberId(), result.versionNo(),
                result.inputSnapshotId(), result.status().name(), result.refScore(), result.displayScore(),
                result.reasonCode(), createdBy, result.createdAt());
        for (Contribution.IndicatorScore s : scores) {
            jdbc.update("""
                    INSERT INTO indicator_score(result_id,indicator_code,raw_value,score,weight,score_state,reason,numerator,denominator)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """, id, s.indicatorCode(), s.rawValue(), s.score(), s.weight(), s.state().name(),
                    s.reason(), s.numerator(), s.denominator());
        }
        return id;
    }

    @Override
    public void updateWorkPointer(long projectId, long cycleId, long memberId, long resultId) {
        jdbc.update("""
                UPDATE evaluation_scope SET current_work_result_id=?, version_seq=version_seq+1
                WHERE project_id=? AND cycle_id=? AND member_id=?
                """, resultId, projectId, cycleId, memberId);
    }

    @Override
    public void saveRevision(long newResultId, long baseResultId, String mode, Long originAppealId,
                             long operatorId, String reason, String deltaJson, LocalDateTime at) {
        jdbc.update("""
                INSERT INTO result_revision(new_result_id,base_result_id,mode,origin_appeal_id,operator_id,reason,delta_json,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, newResultId, baseResultId, mode, originAppealId, operatorId, reason, deltaJson, at);
    }

    @Override
    public String revisionDelta(long newResultId) {
        return jdbc.query("SELECT delta_json FROM result_revision WHERE new_result_id=?",
                (rs, i) -> rs.getString(1), newResultId).stream().findFirst().orElse(null);
    }

    @Override
    public List<Long> revisionChain(long resultId) {
        List<Long> chain = new ArrayList<>();
        Long current = resultId;
        while (current != null && chain.size() < 1000) {
            chain.add(current);
            Long base = jdbc.query("SELECT base_result_id FROM result_revision WHERE new_result_id=?",
                    (rs, i) -> rs.getLong(1), current).stream().findFirst().orElse(null);
            if (base == null || base.equals(current)) break;
            current = base;
        }
        return chain;
    }

    @Override
    public Optional<Contribution.Result> result(long resultId) {
        return jdbc.query("SELECT * FROM contribution_result WHERE id=?", (rs, i) -> mapResult(rs), resultId)
                .stream().findFirst();
    }

    @Override
    public List<Contribution.IndicatorScore> scores(long resultId) {
        return jdbc.query("SELECT * FROM indicator_score WHERE result_id=? ORDER BY indicator_code",
                (rs, i) -> new Contribution.IndicatorScore(rs.getString("indicator_code"),
                        rs.getBigDecimal("raw_value"), rs.getBigDecimal("score"), rs.getBigDecimal("weight"),
                        Contribution.ScoreState.valueOf(rs.getString("score_state")), rs.getString("reason"),
                        rs.getString("numerator"), rs.getString("denominator")), resultId);
    }

    @Override
    public List<Contribution.Result> resultsFor(long projectId, long cycleId, long memberId) {
        return jdbc.query("""
                SELECT * FROM contribution_result WHERE project_id=? AND cycle_id=? AND member_id=? ORDER BY version_no
                """, (rs, i) -> mapResult(rs), projectId, cycleId, memberId);
    }

    @Override
    public Optional<String> receipt(long projectId, long operatorId, String operation, String requestKey) {
        return jdbc.query("""
                SELECT response_json FROM evaluation_write_request
                WHERE project_id=? AND operator_id=? AND operation=? AND request_key=?
                """, (rs, i) -> rs.getString("response_json"), projectId, operatorId, operation, requestKey)
                .stream().findFirst();
    }

    @Override
    public Optional<String[]> receiptPayload(long projectId, long operatorId, String operation, String requestKey) {
        return jdbc.query("""
                SELECT payload_hash,response_json FROM evaluation_write_request
                WHERE project_id=? AND operator_id=? AND operation=? AND request_key=?
                """, (rs, i) -> new String[]{rs.getString("payload_hash"), rs.getString("response_json")},
                projectId, operatorId, operation, requestKey).stream().findFirst();
    }

    @Override
    public void writeReceipt(long projectId, long operatorId, String operation, String requestKey,
                             String payloadHash, String responseJson, LocalDateTime at) {
        jdbc.update("""
                INSERT INTO evaluation_write_request(project_id,operator_id,operation,request_key,payload_hash,response_json,created_at)
                VALUES (?,?,?,?,?,?,?)
                """, projectId, operatorId, operation, requestKey, payloadHash, responseJson, at);
    }

    @Override
    public long countResults() {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM contribution_result", Long.class);
        return n == null ? 0 : n;
    }

    @Override
    public boolean publish(long resultId, long projectId, long cycleId, long memberId,
                           long publisherId, LocalDateTime at) {
        try {
            jdbc.update("""
                    INSERT INTO result_publication(result_id,project_id,cycle_id,member_id,publisher_id,published_at)
                    VALUES (?,?,?,?,?,?)
                    """, resultId, projectId, cycleId, memberId, publisherId, at);
            return true;
        } catch (org.springframework.dao.DuplicateKeyException e) {
            return false;
        }
    }

    @Override
    public Optional<Contribution.Publication> publication(long resultId) {
        return jdbc.query("SELECT * FROM result_publication WHERE result_id=?",
                (rs, i) -> new Contribution.Publication(rs.getLong("result_id"), rs.getLong("project_id"),
                        rs.getLong("cycle_id"), rs.getLong("member_id"), rs.getLong("publisher_id"),
                        rs.getObject("published_at", LocalDateTime.class)), resultId).stream().findFirst();
    }

    @Override
    public boolean markPublished(long resultId) {
        return jdbc.update("UPDATE contribution_result SET result_status='PUBLISHED' WHERE id=? AND result_status='DRAFT'",
                resultId) == 1;
    }

    @Override
    public boolean isCurrentWork(long projectId, long cycleId, long memberId, long resultId) {
        Long cur = jdbc.queryForObject("""
                SELECT current_work_result_id FROM evaluation_scope
                WHERE project_id=? AND cycle_id=? AND member_id=?
                """, Long.class, projectId, cycleId, memberId);
        return cur != null && cur == resultId;
    }

    @Override
    public List<Contribution.Result> publishedResults(long projectId, long cycleId, Long teamId) {
        String sql = """
                SELECT r.* FROM contribution_result r
                JOIN result_publication p ON p.result_id=r.id
                WHERE r.project_id=? AND r.cycle_id=?
                """;
        if (teamId != null) {
            sql += " AND r.member_id IN (SELECT id FROM membership WHERE team_id=?)";
            return jdbc.query(sql + " ORDER BY r.member_id", (rs, i) -> mapResult(rs), projectId, cycleId, teamId);
        }
        return jdbc.query(sql + " ORDER BY r.member_id", (rs, i) -> mapResult(rs), projectId, cycleId);
    }

    private Contribution.Scope mapScope(ResultSet rs) throws SQLException {
        long wid = rs.getLong("current_work_result_id");
        return new Contribution.Scope(rs.getLong("project_id"), rs.getLong("cycle_id"), rs.getLong("member_id"),
                rs.wasNull() ? null : wid, rs.getLong("version_seq"));
    }

    private Contribution.Result mapResult(ResultSet rs) throws SQLException {
        return new Contribution.Result(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("cycle_id"),
                rs.getLong("member_id"), rs.getLong("version_no"), rs.getLong("input_snapshot_id"),
                Contribution.ResultStatus.valueOf(rs.getString("result_status")),
                rs.getBigDecimal("ref_score"), rs.getBigDecimal("display_score"), rs.getString("reason_code"),
                rs.getObject("created_at", LocalDateTime.class));
    }
}
