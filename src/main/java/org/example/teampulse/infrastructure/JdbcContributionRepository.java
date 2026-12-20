package org.example.teampulse.infrastructure;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.example.teampulse.domain.Contribution;
import org.example.teampulse.repository.ContributionRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcContributionRepository implements ContributionRepository {
    private final CollaborationJdbc db;
    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    JdbcContributionRepository(CollaborationJdbc db, JsonMapper mapper) {
        this.db = db;
        this.jdbc = db.jdbc;
        this.mapper = mapper;
    }

    @Override
    public long nextRuleVersion(long projectId) {
        Long v = jdbc.queryForObject("SELECT MAX(version_no) FROM rule_version WHERE project_id=?", Long.class, projectId);
        return (v == null ? 0 : v) + 1;
    }

    @Override
    public long saveRule(Contribution.RuleVersion rule) {
        long id = db.insert("""
                INSERT INTO rule_version(project_id,cycle_id,version_no,name,algorithm_version,
                    peer_policy_fingerprint,min_valid_reviews,data_cutoff,params_json,status,
                    effective_at,expires_at,created_by,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, rule.projectId(), rule.cycleId(), rule.versionNo(), rule.name(), rule.algorithmVersion(),
                rule.peerPolicyFingerprint(), rule.minValidReviews(), rule.dataCutoff(), rule.paramsJson(),
                rule.status(), rule.effectiveAt(), rule.expiresAt(), rule.createdBy(), rule.createdAt());
        for (var e : rule.weights().entrySet()) {
            jdbc.update("INSERT INTO indicator_weight(rule_version_id,indicator_code,weight) VALUES (?,?,?)",
                    id, e.getKey(), e.getValue());
        }
        return id;
    }

    @Override
    public Optional<Contribution.RuleVersion> rule(long projectId, long ruleId) {
        return jdbc.query("SELECT * FROM rule_version WHERE project_id=? AND id=?",
                (rs, i) -> mapRule(rs), projectId, ruleId).stream().findFirst();
    }

    @Override
    public List<Contribution.RuleVersion> rules(long projectId) {
        return jdbc.query("SELECT * FROM rule_version WHERE project_id=? ORDER BY version_no DESC",
                (rs, i) -> mapRule(rs), projectId);
    }

    private Contribution.RuleVersion mapRule(ResultSet rs) throws SQLException {
        Map<String, BigDecimal> weights = new LinkedHashMap<>();
        jdbc.query("SELECT indicator_code,weight FROM indicator_weight WHERE rule_version_id=? ORDER BY indicator_code",
                new org.springframework.jdbc.core.RowCallbackHandler() {
                    @Override public void processRow(ResultSet r) throws SQLException {
                        weights.put(r.getString("indicator_code"), r.getBigDecimal("weight"));
                    }
                }, rs.getLong("id"));
        return new Contribution.RuleVersion(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("cycle_id"),
                rs.getLong("version_no"), rs.getString("name"), rs.getString("algorithm_version"),
                rs.getString("peer_policy_fingerprint"), rs.getInt("min_valid_reviews"),
                rs.getObject("data_cutoff", LocalDateTime.class), rs.getString("params_json"),
                rs.getString("status"), rs.getObject("effective_at", LocalDateTime.class),
                rs.getObject("expires_at", LocalDateTime.class), weights,
                rs.getLong("created_by"), rs.getObject("created_at", LocalDateTime.class));
    }

    @Override
    public boolean activateRule(long projectId, long ruleId) {
        return jdbc.update("UPDATE rule_version SET status='ACTIVE' WHERE project_id=? AND id=? AND status='DRAFT'",
                projectId, ruleId) == 1;
    }

    @Override
    public PeerAggregate peerAggregate(long cycleId, long revieweeId, int indicatorCount) {
        // 只采用完整有效提交：分值行数恰为维度数；同一评价者只算一份（唯一键已保证）。
        List<Long> ids = jdbc.query("""
                SELECT s.id FROM peer_review_submission s
                WHERE s.cycle_id=? AND s.reviewee_id=?
                  AND (SELECT COUNT(*) FROM peer_review p WHERE p.submission_id=s.id)=?
                """, (rs, i) -> rs.getLong("id"), cycleId, revieweeId, indicatorCount);
        Map<String, BigDecimal> sums = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<BigDecimal> reviewerMeans = new ArrayList<>();
        for (long sid : ids) {
            List<BigDecimal> scores = jdbc.query("SELECT score FROM peer_review WHERE submission_id=? ORDER BY indicator_code",
                    (rs, i) -> rs.getBigDecimal("score"), sid);
            // 每位评价者：四维等权均值（原始精度，不舍入）
            if (!scores.isEmpty()) {
                BigDecimal s = BigDecimal.ZERO;
                for (BigDecimal v : scores) s = s.add(v);
                reviewerMeans.add(s.divide(BigDecimal.valueOf(scores.size()), 8, java.math.RoundingMode.HALF_UP));
            }
            jdbc.query("SELECT indicator_code,score FROM peer_review WHERE submission_id=?",
                    new org.springframework.jdbc.core.RowCallbackHandler() {
                        @Override public void processRow(ResultSet r) throws SQLException {
                            String code = r.getString("indicator_code");
                            sums.merge(code, r.getBigDecimal("score"), BigDecimal::add);
                            counts.merge(code, 1, Integer::sum);
                        }
                    }, sid);
        }
        Map<String, BigDecimal> averages = new LinkedHashMap<>();
        for (var e : sums.entrySet()) {
            averages.put(e.getKey(), e.getValue().divide(BigDecimal.valueOf(counts.get(e.getKey())), 4, java.math.RoundingMode.HALF_UP));
        }
        return new PeerAggregate(ids.size(), averages, reviewerMeans);
    }

    private record MemberCtx(long accountId, String username, LocalDateTime cycleStart,
                             LocalDateTime cycleEnd, int minValidReviews) {}

    private record TaskRow(long id, String name, int difficulty, long ownerId, String status,
                           LocalDate plannedDue, Integer planVersion) {}

    @Override
    public String collectFacts(long projectId, long cycleId, long memberId, LocalDateTime cycleStart,
                               LocalDateTime dataCutoff, String algorithmVersion) {
        MemberCtx m = jdbc.query("""
                SELECT m.account_id, u.username,
                       c.start_at AS cycle_start, c.end_at AS cycle_end, c.min_valid_reviews
                FROM membership m JOIN user_account u ON u.id=m.account_id
                JOIN review_cycle c ON c.project_id=?
                WHERE m.id=? AND c.id=?
                """, (rs, i) -> new MemberCtx(rs.getLong("account_id"), rs.getString("username"),
                rs.getObject("cycle_start", LocalDateTime.class), rs.getObject("cycle_end", LocalDateTime.class),
                rs.getInt("min_valid_reviews")), projectId, memberId, cycleId)
                .stream().findFirst().orElseThrow();

        List<Contribution.TaskFact> tasks = collectTasks(projectId, memberId, m.accountId(), cycleStart, dataCutoff);
        Contribution.PeerFact peer = collectPeer(cycleId, memberId, m.minValidReviews(), algorithmVersion);

        Contribution.Facts facts = new Contribution.Facts(
                memberId, m.accountId(), m.username(), m.cycleStart(), m.cycleEnd(),
                dataCutoff, "Asia/Shanghai", algorithmVersion, tasks, peer);
        return mapper.writeValueAsString(facts);
    }

    /**
     * 读取计划版本号。schedule_plan_version.version_no 为 BIGINT，驱动返回 Long；
     * 直接 (Integer) 强转会在存在有效计划版本时抛 ClassCastException（HTTP 500），故按 Number 统一转换。
     */
    private static Integer planVersionOf(ResultSet rs) throws SQLException {
        Object v = rs.getObject("plan_version");
        return v == null ? null : ((Number) v).intValue();
    }

    private List<Contribution.TaskFact> collectTasks(long projectId, long memberId, long ownerAccountId,
                                                     LocalDateTime cycleStart, LocalDateTime dataCutoff) {
        List<Contribution.TaskFact> out = new ArrayList<>();
        List<TaskRow> rows = jdbc.query("""
                SELECT t.id, t.name, t.difficulty, t.owner_id, t.status, t.due_date,
                       COALESCE(pi.planned_due_date, t.due_date) AS planned_due,
                       pv.version_no AS plan_version
                FROM task t
                LEFT JOIN schedule_plan_item pi ON pi.task_id=t.id
                  AND pi.plan_version_id=(SELECT spv.id FROM schedule_plan_version spv
                      WHERE spv.project_id=t.project_id AND spv.effective_at<=?
                      ORDER BY spv.version_no DESC LIMIT 1)
                LEFT JOIN schedule_plan_version pv ON pv.id=pi.plan_version_id
                WHERE t.project_id=? AND t.owner_id=? AND t.created_at<=? AND t.status<>'CANCELLED'
                ORDER BY t.id
                """, (rs, i) -> new TaskRow(rs.getLong("id"), rs.getString("name"), rs.getInt("difficulty"),
                rs.getLong("owner_id"), rs.getString("status"),
                rs.getObject("planned_due", LocalDate.class), planVersionOf(rs)),
                cycleStart, projectId, memberId, dataCutoff);
        for (TaskRow r : rows) {
            long taskId = r.id();
            LocalDate plannedDue = r.plannedDue();
            boolean due = plannedDue != null && !plannedDue.plusDays(1).atStartOfDay().isAfter(dataCutoff);
            List<LocalDateTime> approvals = jdbc.query("""
                    SELECT created_at FROM review_record
                    WHERE task_id=? AND action='APPROVE' AND created_at<=? ORDER BY created_at
                    """, (rs, i) -> rs.getObject("created_at", LocalDateTime.class), taskId, dataCutoff);
            boolean statusDone = "DONE".equals(r.status());
            boolean completed = statusDone && !approvals.isEmpty();
            boolean onTime = completed && plannedDue != null
                    && !approvals.get(0).isAfter(plannedDue.plusDays(1).atStartOfDay());
            long validRecords = Objects.requireNonNull(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM work_log
                    WHERE task_id=? AND author_id=? AND verify_status='VERIFIED' AND verified_at<=?
                    """, Long.class, taskId, ownerAccountId, dataCutoff));
            List<Integer> quality = jdbc.query("""
                    SELECT quality_score FROM review_record
                    WHERE task_id=? AND action='APPROVE' AND quality_score IS NOT NULL AND created_at<=?
                    """, (rs, i) -> rs.getInt("quality_score"), taskId, dataCutoff);
            out.add(new Contribution.TaskFact(taskId, r.name(), r.difficulty(), r.ownerId(), r.status(),
                    completed, onTime, due, plannedDue, r.planVersion() == null ? null : "V" + r.planVersion(),
                    true, validRecords > 0, quality, completed ? "" : "未完成或缺完成性审核"));
        }
        return out;
    }

    private record CycleCfg(String indicatorsJson, int scaleMin, int scaleMax) {}

    private Contribution.PeerFact collectPeer(long cycleId, long memberId, int minValidReviews, String algorithmVersion) {
        CycleCfg cycle = jdbc.query("SELECT indicators_json,scale_min,scale_max FROM review_cycle WHERE id=?",
                (rs, i) -> new CycleCfg(rs.getString("indicators_json"), rs.getInt("scale_min"), rs.getInt("scale_max")),
                cycleId).stream().findFirst().orElseThrow();
        List<String> indicators = mapper.readValue(cycle.indicatorsJson(), new TypeReference<List<String>>() {});
        boolean compatible = Contribution.ALGORITHM_P4_V1.equals(algorithmVersion)
                && new HashSet<>(indicators).equals(new HashSet<>(Contribution.P4_V1_DIMENSIONS))
                && indicators.size() == 4
                && cycle.scaleMin() == 1 && cycle.scaleMax() == 5;
        PeerAggregate agg = peerAggregate(cycleId, memberId, indicators.size());
        return new Contribution.PeerFact(agg.validCount(), minValidReviews, agg.validCount() >= minValidReviews,
                agg.averages(), agg.reviewerMeans(), compatible);
    }

    @Override
    public long saveSnapshot(Contribution.InputSnapshot snapshot) {
        return db.insert("""
                INSERT INTO input_snapshot(project_id,cycle_id,rule_version_id,member_id,data_cutoff,
                    algorithm_version,schema_version,facts_json,created_at)
                VALUES (?,?,?,?,?,?,?,?,?)
                """, snapshot.projectId(), snapshot.cycleId(), snapshot.ruleVersionId(), snapshot.memberId(),
                snapshot.dataCutoff(), snapshot.algorithmVersion(), snapshot.schemaVersion(),
                snapshot.factsJson(), snapshot.createdAt());
    }

    @Override
    public Optional<Contribution.InputSnapshot> snapshot(long snapshotId) {
        return jdbc.query("SELECT * FROM input_snapshot WHERE id=?", (rs, i) -> mapSnapshot(rs), snapshotId)
                .stream().findFirst();
    }

    @Override
    public Optional<Contribution.InputSnapshot> findSnapshot(long projectId, long cycleId, long ruleVersionId,
                                                             long memberId, LocalDateTime dataCutoff) {
        return jdbc.query("""
                SELECT * FROM input_snapshot WHERE project_id=? AND cycle_id=? AND rule_version_id=?
                  AND member_id=? AND data_cutoff=?
                """, (rs, i) -> mapSnapshot(rs), projectId, cycleId, ruleVersionId, memberId, dataCutoff)
                .stream().findFirst();
    }

    private Contribution.InputSnapshot mapSnapshot(ResultSet rs) throws SQLException {
        return new Contribution.InputSnapshot(rs.getLong("id"), rs.getLong("project_id"), rs.getLong("cycle_id"),
                rs.getLong("rule_version_id"), rs.getLong("member_id"),
                rs.getObject("data_cutoff", LocalDateTime.class), rs.getString("algorithm_version"),
                rs.getString("schema_version"), rs.getString("facts_json"),
                rs.getObject("created_at", LocalDateTime.class));
    }
}
