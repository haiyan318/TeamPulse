package org.example.teampulse.infrastructure;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.domain.PeerReview;
import org.example.teampulse.repository.PeerReviewRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcPeerReviewRepository implements PeerReviewRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    JdbcPeerReviewRepository(CollaborationJdbc db, JsonMapper mapper) {
        this.db = db;
        this.jdbc = db.jdbc;
        this.mapper = mapper;
    }

    @Override
    public long createCycle(long projectId, String name, LocalDateTime startAt, LocalDateTime endAt,
                            String teamIdsJson, String indicatorsJson, int scaleMin, int scaleMax,
                            int minValidReviews, String visibility, long actorId, LocalDateTime at,
                            BigDecimal scoreStep) {
        String policy = mapper.writeValueAsString(Map.of(
                "teamIds", teamIdsJson, "indicators", indicatorsJson,
                "scaleMin", scaleMin, "scaleMax", scaleMax,
                "minValidReviews", minValidReviews, "visibility", visibility));
        String fingerprint = org.example.teampulse.application.evaluation.Hash.sha256(policy);
        return db.insert("""
                INSERT INTO review_cycle(project_id,name,start_at,end_at,status,team_ids_json,indicators_json,
                    scale_min,scale_max,min_valid_reviews,visibility,policy_json,policy_fingerprint,created_by,created_at,score_step)
                VALUES (?,?,?,?,'DRAFT',?,?,?,?,?,?,?,?,?,?,?)
                """, projectId, name, startAt, endAt, teamIdsJson, indicatorsJson, scaleMin, scaleMax,
                minValidReviews, visibility, policy, fingerprint, actorId, at,
                scoreStep == null ? BigDecimal.ONE : scoreStep);
    }

    @Override
    public boolean openCycle(long projectId, long cycleId, String policyJson, String fingerprint) {
        return jdbc.update("""
                UPDATE review_cycle SET status='OPEN', policy_json=?, policy_fingerprint=?
                WHERE project_id=? AND id=? AND status='DRAFT'
                """, policyJson, fingerprint, projectId, cycleId) == 1;
    }

    @Override
    public Optional<PeerReview.Cycle> findCycle(long projectId, long cycleId) {
        return jdbc.query("SELECT * FROM review_cycle WHERE project_id=? AND id=?",
                (rs, i) -> mapCycle(rs), projectId, cycleId).stream().findFirst();
    }

    @Override
    public List<PeerReview.Cycle> listCycles(long projectId) {
        return jdbc.query("SELECT * FROM review_cycle WHERE project_id=? ORDER BY id DESC",
                (rs, i) -> mapCycle(rs), projectId);
    }

    private PeerReview.Cycle mapCycle(java.sql.ResultSet rs) throws java.sql.SQLException {
        BigDecimal step = null;
        try {
            step = rs.getBigDecimal("score_step");
        } catch (java.sql.SQLException ignored) {
            // 旧库未升级 016 时按默认步长 1 处理
        }
        return new PeerReview.Cycle(rs.getLong("id"), rs.getLong("project_id"), rs.getString("name"),
                rs.getObject("start_at", LocalDateTime.class), rs.getObject("end_at", LocalDateTime.class),
                PeerReview.Cycle.Status.valueOf(rs.getString("status")),
                mapper.readValue(rs.getString("team_ids_json"), new TypeReference<List<Long>>() {}),
                mapper.readValue(rs.getString("indicators_json"), new TypeReference<List<String>>() {}),
                rs.getInt("scale_min"), rs.getInt("scale_max"), rs.getInt("min_valid_reviews"),
                rs.getString("visibility"), rs.getString("policy_json"), rs.getString("policy_fingerprint"),
                rs.getLong("created_by"), rs.getObject("created_at", LocalDateTime.class),
                step == null ? BigDecimal.ONE : step);
    }

    @Override
    public void lockCycle(long projectId, long cycleId) {
        jdbc.query("SELECT id FROM review_cycle WHERE project_id=? AND id=? FOR UPDATE",
                (rs, i) -> rs.getLong("id"), projectId, cycleId);
    }

    @Override
    public Optional<PeerReview.Receipt> receipt(long cycleId, long reviewerId, String requestKey) {
        return receiptQuery(cycleId, reviewerId, requestKey, false);
    }

    @Override
    public Optional<PeerReview.Receipt> receiptForUpdate(long cycleId, long reviewerId, String requestKey) {
        return receiptQuery(cycleId, reviewerId, requestKey, true);
    }

    private Optional<PeerReview.Receipt> receiptQuery(long cycleId, long reviewerId, String requestKey, boolean lock) {
        return jdbc.query("""
                SELECT id, cycle_id, request_key, submitted_at FROM peer_review_submission
                WHERE cycle_id=? AND reviewer_id=? AND request_key=?
                """ + (lock ? " FOR UPDATE" : ""),
                (rs, i) -> new PeerReview.Receipt(rs.getLong("id"), rs.getLong("cycle_id"),
                "SUBMITTED", rs.getObject("submitted_at", LocalDateTime.class)),
                cycleId, reviewerId, requestKey).stream().findFirst();
    }

    @Override
    public Optional<PeerReview.Submission> findSubmission(long cycleId, long reviewerId, long revieweeId) {
        return findSubmissionQuery(cycleId, reviewerId, revieweeId, false);
    }

    @Override
    public Optional<PeerReview.Submission> findSubmissionForUpdate(long cycleId, long reviewerId, long revieweeId) {
        return findSubmissionQuery(cycleId, reviewerId, revieweeId, true);
    }

    private Optional<PeerReview.Submission> findSubmissionQuery(long cycleId, long reviewerId, long revieweeId,
                                                                boolean lock) {
        return jdbc.query("SELECT * FROM peer_review_submission WHERE cycle_id=? AND reviewer_id=? AND reviewee_id=?"
                        + (lock ? " FOR UPDATE" : ""),
                (rs, i) -> mapSubmission(rs), cycleId, reviewerId, revieweeId).stream().findFirst();
    }

    @Override
    public long insertSubmission(long cycleId, long projectId, long reviewerId, long revieweeId, String comment,
                                 String requestKey, String payloadHash, LocalDateTime at,
                                 Map<String, BigDecimal> scores) {
        long id = db.insert("""
                INSERT INTO peer_review_submission(cycle_id,project_id,reviewer_id,reviewee_id,comment,
                    request_key,payload_hash,submitted_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, cycleId, projectId, reviewerId, revieweeId, comment, requestKey, payloadHash, at);
        for (var e : scores.entrySet()) {
            jdbc.update("INSERT INTO peer_review(submission_id,indicator_code,score) VALUES (?,?,?)",
                    id, e.getKey(), e.getValue());
        }
        return id;
    }

    @Override
    public List<PeerReview.Submission> listByCycle(long cycleId) {
        return jdbc.query("SELECT * FROM peer_review_submission WHERE cycle_id=? ORDER BY id",
                (rs, i) -> mapSubmission(rs), cycleId);
    }

    @Override
    public Optional<String> writeReceipt(long projectId, long operatorId, String operation, String requestKey,
                                         String payloadHash, String responseJson, LocalDateTime at) {
        try {
            jdbc.update("""
                    INSERT INTO evaluation_write_request(project_id,operator_id,operation,request_key,payload_hash,response_json,created_at)
                    VALUES (?,?,?,?,?,?,?)
                    """, projectId, operatorId, operation, requestKey, payloadHash, responseJson, at);
        } catch (DuplicateKeyException dup) {
            return jdbc.query("""
                    SELECT response_json FROM evaluation_write_request
                    WHERE project_id=? AND operator_id=? AND operation=? AND request_key=?
                    """, (rs, i) -> rs.getString("response_json"), projectId, operatorId, operation, requestKey)
                    .stream().findFirst();
        }
        return Optional.of(responseJson);
    }

    @Override
    public List<PeerReview.Submission> submissionsForCycle(long cycleId) {
        return listByCycle(cycleId);
    }

    private PeerReview.Submission mapSubmission(java.sql.ResultSet rs) throws java.sql.SQLException {
        long id = rs.getLong("id");
        Map<String, BigDecimal> scores = new LinkedHashMap<>();
        jdbc.query("SELECT indicator_code,score FROM peer_review WHERE submission_id=? ORDER BY indicator_code",
                new org.springframework.jdbc.core.RowCallbackHandler() {
                    @Override
                    public void processRow(java.sql.ResultSet rs) throws java.sql.SQLException {
                        scores.put(rs.getString("indicator_code"), rs.getBigDecimal("score"));
                    }
                }, id);
        return new PeerReview.Submission(id, rs.getLong("cycle_id"), rs.getLong("project_id"),
                rs.getLong("reviewer_id"), rs.getLong("reviewee_id"), rs.getString("comment"),
                rs.getString("request_key"), rs.getString("payload_hash"),
                rs.getObject("submitted_at", LocalDateTime.class), scores);
    }
}
