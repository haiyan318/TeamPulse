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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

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

    /**
     * D04：同一项目+周期在同一时点最多一套有效规则。
     * 先在同一事务中锁定并取出目标规则及其周期，再按已取到的周期更新旧版和目标版。
     * 不得在 UPDATE 的子查询里再读 rule_version 本身——MySQL 会报
     * ERROR 1093 (You can't specify target table for update in FROM clause)。
     */
    @Override
    public boolean activateRule(long projectId, long ruleId, LocalDateTime at) {
        // 锁定目标规则，取出其周期；项目行已由 lockOwnedProject 串行化。
        List<Long> target = jdbc.query("""
                SELECT cycle_id FROM rule_version
                WHERE project_id=? AND id=? AND status='DRAFT'
                FOR UPDATE
                """, (rs, i) -> rs.getLong("cycle_id"), projectId, ruleId);
        if (target.isEmpty()) return false;
        long cycleId = target.get(0);

        // 旧版原子失效并保留历史与失效时间（按已取到的周期，不再自引用同表）。
        jdbc.update("""
                UPDATE rule_version SET status='DISABLED', expires_at=?
                WHERE project_id=? AND cycle_id=? AND status='ACTIVE' AND expires_at IS NULL AND id<>?
                """, at, projectId, cycleId, ruleId);
        return jdbc.update("""
                UPDATE rule_version SET status='ACTIVE', effective_at=?, expires_at=NULL
                WHERE project_id=? AND id=? AND status='DRAFT'
                """, at, projectId, ruleId) == 1;
    }

    @Override
    public PeerAggregate peerAggregate(long cycleId, long revieweeId, int indicatorCount) {
        return peerAggregate(cycleId, revieweeId, indicatorCount, null);
    }

    @Override
    public PeerAggregate peerAggregate(long cycleId, long revieweeId, int indicatorCount, LocalDateTime cutoff) {
        // 只采用完整有效提交：分值行数恰为维度数；同一评价者只算一份（唯一键已保证）。
        // D03：冻结输入必须按提交时间过滤，不得提前计入截止之后的评价。
        String sql = """
                SELECT s.id FROM peer_review_submission s
                WHERE s.cycle_id=? AND s.reviewee_id=?
                  AND (SELECT COUNT(*) FROM peer_review p WHERE p.submission_id=s.id)=?
                """;
        List<Long> ids = cutoff == null
                ? jdbc.query(sql, (rs, i) -> rs.getLong("id"), cycleId, revieweeId, indicatorCount)
                : jdbc.query(sql + " AND s.submitted_at<=?",
                        (rs, i) -> rs.getLong("id"), cycleId, revieweeId, indicatorCount, cutoff);
        Map<String, BigDecimal> sums = new LinkedHashMap<>();
        Map<String, Integer> counts = new LinkedHashMap<>();
        List<BigDecimal> reviewerMeans = new ArrayList<>();
        boolean integral = true;
        for (long sid : ids) {
            List<BigDecimal> scores = jdbc.query("SELECT score FROM peer_review WHERE submission_id=? ORDER BY indicator_code",
                    (rs, i) -> rs.getBigDecimal("score"), sid);
            // D10：P4_V1 为整数策略，原始分出现小数即视为量表不兼容。
            for (BigDecimal v : scores) {
                if (v != null && v.stripTrailingZeros().scale() > 0) integral = false;
            }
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
        return new PeerAggregate(ids.size(), averages, reviewerMeans, integral);
    }

    private record MemberCtx(long accountId, String username, LocalDateTime cycleStart,
                             LocalDateTime cycleEnd, int minValidReviews) {}

    private record TaskRow(long id, String name, int difficulty, long ownerId, String status,
                           LocalDate taskDue, LocalDateTime createdAt) {}

    private record Assignment(long memberId, int difficulty, long revision) {}

    private record StatusAt(String status, LocalDateTime changedAt, long rowVersion, boolean fromHistory) {}

    private record PlanAt(Long planVersionId, Long planItemId, Long versionNo, LocalDate plannedDue,
                          LocalDateTime effectiveAt, String selection) {}

    private record ReviewAt(long id, long evidenceId, String action, Integer qualityScore,
                            LocalDateTime createdAt) {}

    private record LogAt(long id, String asOfStatus, Long asOfVerificationId, Long asOfVerifiedVersion,
                         Long asOfRevisionVersion, String currentStatus, LocalDateTime verifiedAt) {}

    @Override
    public String collectFacts(long projectId, long cycleId, long memberId, LocalDateTime cycleStart,
                               LocalDateTime dataCutoff, Contribution.RuleVersion rule) {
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

        List<Map<String, Object>> trace = new ArrayList<>();
        List<Contribution.TaskFact> tasks = collectTasks(projectId, memberId, m.accountId(),
                cycleStart, dataCutoff, trace);
        Contribution.PeerFact peer = collectPeer(cycleId, memberId, m.minValidReviews(),
                rule.algorithmVersion(), dataCutoff);

        Contribution.Facts facts = new Contribution.Facts(
                memberId, m.accountId(), m.username(), m.cycleStart(), m.cycleEnd(),
                dataCutoff, "Asia/Shanghai", rule.algorithmVersion(), tasks, peer);

        // D17：快照必须自带规则参数、六项权重与可追溯的核对/计划/审核版本依据。
        ObjectNode root = (ObjectNode) mapper.readTree(mapper.writeValueAsString(facts));
        Map<String, Object> ruleInfo = new LinkedHashMap<>();
        ruleInfo.put("ruleVersionId", rule.id());
        ruleInfo.put("versionNo", rule.versionNo());
        ruleInfo.put("name", rule.name());
        ruleInfo.put("algorithmVersion", rule.algorithmVersion());
        ruleInfo.put("peerPolicyFingerprint", rule.peerPolicyFingerprint());
        ruleInfo.put("minValidReviews", rule.minValidReviews());
        ruleInfo.put("dataCutoff", String.valueOf(rule.dataCutoff()));
        ruleInfo.put("paramsJson", rule.paramsJson());
        ruleInfo.put("weights", rule.weights());
        root.set("rule", mapper.readTree(mapper.writeValueAsString(ruleInfo)));
        Map<String, Object> basis = new LinkedHashMap<>();
        basis.put("cycleStart", String.valueOf(cycleStart));
        basis.put("dataCutoff", String.valueOf(dataCutoff));
        basis.put("tasks", trace);
        root.set("traceBasis", mapper.readTree(mapper.writeValueAsString(basis)));
        return mapper.writeValueAsString(root);
    }

    /** 读取计划版本号。schedule_plan_version.version_no 为 BIGINT，驱动返回 Long。 */
    private static Integer planVersionOf(ResultSet rs) throws SQLException {
        Object v = rs.getObject("plan_version");
        return v == null ? null : ((Number) v).intValue();
    }

    private static Long longOrNull(ResultSet rs, String column) throws SQLException {
        Object v = rs.getObject(column);
        return v == null ? null : ((Number) v).longValue();
    }

    private List<Contribution.TaskFact> collectTasks(long projectId, long memberId, long ownerAccountId,
                                                     LocalDateTime cycleStart, LocalDateTime dataCutoff,
                                                     List<Map<String, Object>> trace) {
        List<Contribution.TaskFact> out = new ArrayList<>();
        List<TaskRow> rows = jdbc.query("""
                SELECT t.id, t.name, t.difficulty, t.owner_id, t.status, t.due_date, t.created_at
                FROM task t
                WHERE t.project_id=? AND t.created_at<=?
                ORDER BY t.id
                """, (rs, i) -> new TaskRow(rs.getLong("id"), rs.getString("name"), rs.getInt("difficulty"),
                rs.getLong("owner_id"), rs.getString("status"),
                rs.getObject("due_date", LocalDate.class), rs.getObject("created_at", LocalDateTime.class)),
                projectId, dataCutoff);

        for (TaskRow r : rows) {
            long taskId = r.id();
            // D13：按截止时有效的分工取数，而不是任务当前负责人；历史缺失时不得退回当前主责。
            Assignment asOf = assignmentAt(taskId, dataCutoff);
            boolean assignmentMissing = asOf == null;
            long ownerId = assignmentMissing ? r.ownerId() : asOf.memberId();
            if (ownerId != memberId) continue;
            int difficulty = assignmentMissing ? r.difficulty() : asOf.difficulty();

            // D13：按截止时有效的任务状态取数；历史缺失时不得退回当前状态。
            StatusAt statusAt = statusAt(taskId, r.status(), dataCutoff);
            boolean statusMissing = !statusAt.fromHistory();
            if (!statusMissing && "CANCELLED".equals(statusAt.status())) continue;

            // D02：计划基线。既有任务取周期起点版本；周期中新任务取截止前首个包含该任务的生效计划项。
            PlanAt plan = planAt(projectId, taskId, r.createdAt(), cycleStart, dataCutoff);
            LocalDate plannedDue = plan == null ? null : plan.plannedDue();
            boolean planMissing = plan == null;
            boolean due = plannedDue != null && !plannedDue.plusDays(1).atStartOfDay().isAfter(dataCutoff);

            // D14：每个成果只认截止时仍有效的最后一条审核动作；被重开的旧批准作废。
            List<ReviewAt> effective = effectiveReviews(taskId, dataCutoff);
            boolean statusDone = !statusMissing && "DONE".equals(statusAt.status());
            boolean completed = statusDone && !effective.isEmpty();
            LocalDateTime completedAt = statusDone && statusAt.changedAt() != null
                    ? statusAt.changedAt()
                    : effective.stream().map(ReviewAt::createdAt).filter(Objects::nonNull)
                            .min(Comparator.naturalOrder()).orElse(null);
            boolean onTime = completed && plannedDue != null && completedAt != null
                    && !completedAt.isAfter(plannedDue.plusDays(1).atStartOfDay());

            // D15：逐个必需评分对象检查，任一获准成果缺质量分即整体缺失（不得只取有分的）。
            List<Integer> quality = new ArrayList<>();
            List<Long> reviewIds = new ArrayList<>();
            boolean anyQualityMissing = false;
            for (ReviewAt rv : effective) {
                reviewIds.add(rv.id());
                if (rv.qualityScore() == null) anyQualityMissing = true;
                else quality.add(rv.qualityScore());
            }

            // D13：工作记录核对按截止时的核对历史取数，并绑定截止时的修订版本。
            List<LogAt> logs = logsAt(taskId, ownerAccountId, dataCutoff);
            List<Long> verificationIds = new ArrayList<>();
            long validRecords = 0;
            boolean versionMismatch = false;
            for (LogAt lg : logs) {
                boolean valid;
                if (lg.asOfStatus() != null) {
                    // 待核对修订不得沿用旧结论：核对绑定的版本必须等于截止时的修订版本。
                    boolean bound = lg.asOfRevisionVersion() == null
                            || lg.asOfVerifiedVersion() == null
                            || lg.asOfVerifiedVersion().equals(lg.asOfRevisionVersion());
                    if (!bound) versionMismatch = true;
                    valid = bound && "VERIFIED".equals(lg.asOfStatus());
                    if (valid && lg.asOfVerificationId() != null) verificationIds.add(lg.asOfVerificationId());
                } else {
                    valid = "VERIFIED".equals(lg.currentStatus()) && lg.verifiedAt() != null
                            && !lg.verifiedAt().isAfter(dataCutoff);
                }
                if (valid) validRecords++;
            }

            // D15/D13：保留应评分对象并显式标记缺失，不得被静默剔除。
            List<String> notes = new ArrayList<>();
            if (planMissing) notes.add(Contribution.PLAN_HISTORY_MISSING);
            if (assignmentMissing) notes.add(Contribution.ASSIGNMENT_HISTORY_MISSING);
            if (statusMissing) notes.add(Contribution.STATUS_HISTORY_MISSING);
            if (versionMismatch) notes.add(Contribution.VERIFICATION_VERSION_MISMATCH);
            if (completed && anyQualityMissing) notes.add(Contribution.QUALITY_MISSING);
            if (!completed) notes.add("未完成或缺完成性审核");

            Map<String, Object> t = new LinkedHashMap<>();
            t.put("taskId", taskId);
            t.put("assignmentRevision", assignmentMissing ? null : asOf.revision());
            t.put("statusRowVersion", statusMissing ? null : statusAt.rowVersion());
            t.put("statusFromHistory", statusAt.fromHistory());
            t.put("planSelection", plan == null ? "MISSING" : plan.selection());
            t.put("planVersionId", plan == null ? null : plan.planVersionId());
            t.put("planItemId", plan == null ? null : plan.planItemId());
            t.put("planVersionNo", plan == null ? null : plan.versionNo());
            // D17：冻结实际生效口径与完整选取依据。
            t.put("planEffectiveAt", plan == null || plan.effectiveAt() == null ? null : plan.effectiveAt().toString());
            t.put("planAsOf", cycleStart == null ? null : cycleStart.toString());
            t.put("dueBoundary", plannedDue == null ? null : plannedDue.plusDays(1).atStartOfDay().toString());
            t.put("reviewRecordIds", reviewIds);
            t.put("workLogVerificationIds", verificationIds);
            trace.add(t);

            // D13：分工或状态历史缺失时来源不完整，VALID_RECORD 必须记缺失而不是按当前值出分。
            // 任务本身仍计入应评分对象（不得静默剔除），但完成性与按时性一律按"无法确认"处理。
            boolean sourceComplete = !assignmentMissing && !statusMissing && !versionMismatch;
            out.add(new Contribution.TaskFact(taskId, r.name(), difficulty, ownerId, statusAt.status(),
                    completed, onTime, due, plannedDue,
                    plan == null || plan.versionNo() == null ? null : "V" + plan.versionNo(),
                    sourceComplete, validRecords > 0, quality, String.join(";", notes)));
        }
        return out;
    }

    /** 截止时有效的任务分工：取 effective_at<=cutoff 的最大 revision，优先主责。 */
    private Assignment assignmentAt(long taskId, LocalDateTime cutoff) {
        List<Assignment> rows = jdbc.query("""
                SELECT member_id, difficulty, revision FROM task_assignment
                WHERE task_id=? AND effective_at<=?
                  AND revision=(SELECT MAX(revision) FROM task_assignment WHERE task_id=? AND effective_at<=?)
                ORDER BY is_main DESC, member_id
                """, (rs, i) -> new Assignment(rs.getLong("member_id"), rs.getInt("difficulty"), rs.getLong("revision")),
                taskId, cutoff, taskId, cutoff);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 截止时有效的任务状态：取 changed_at<=cutoff 的最后一条状态历史。 */
    private StatusAt statusAt(long taskId, String currentStatus, LocalDateTime cutoff) {
        List<StatusAt> rows = jdbc.query("""
                SELECT to_status, changed_at, row_version FROM task_status_history
                WHERE task_id=? AND changed_at<=?
                ORDER BY row_version DESC, changed_at DESC
                """, (rs, i) -> new StatusAt(rs.getString("to_status"),
                rs.getObject("changed_at", LocalDateTime.class), rs.getLong("row_version"), true),
                taskId, cutoff);
        return rows.isEmpty() ? new StatusAt(currentStatus, null, 0, false) : rows.get(0);
    }

    /**
     * D02：计划基线选取。
     * 既有任务（创建于周期起点之前）取周期起点生效的版本；周期中新任务取截止前首个包含该任务的生效计划项。
     * 两者都取不到时返回 null，由上层标记 PLAN_HISTORY_MISSING（不得退回任务日期）。
     */
    private PlanAt planAt(long projectId, long taskId, LocalDateTime taskCreatedAt,
                          LocalDateTime cycleStart, LocalDateTime cutoff) {
        boolean existing = taskCreatedAt != null && !taskCreatedAt.isAfter(cycleStart);
        if (existing) {
            List<PlanAt> rows = jdbc.query("""
                    SELECT pi.plan_version_id, pi.id, spv.version_no, pi.planned_due_date, spv.effective_at
                    FROM schedule_plan_item pi JOIN schedule_plan_version spv ON spv.id=pi.plan_version_id
                    WHERE pi.task_id=? AND pi.project_id=?
                      AND spv.id=(SELECT s2.id FROM schedule_plan_version s2
                                  WHERE s2.project_id=? AND s2.effective_at<=?
                                  ORDER BY s2.version_no DESC LIMIT 1)
                    """, (rs, i) -> new PlanAt(longOrNull(rs, "plan_version_id"), longOrNull(rs, "id"),
                    longOrNull(rs, "version_no"), rs.getObject("planned_due_date", LocalDate.class),
                    rs.getObject("effective_at", LocalDateTime.class), "CYCLE_START"),
                    taskId, projectId, projectId, cycleStart);
            return rows.isEmpty() ? null : rows.get(0);
        }
        List<PlanAt> rows = jdbc.query("""
                SELECT pi.plan_version_id, pi.id, spv.version_no, pi.planned_due_date, spv.effective_at
                FROM schedule_plan_item pi JOIN schedule_plan_version spv ON spv.id=pi.plan_version_id
                WHERE pi.task_id=? AND pi.project_id=? AND spv.effective_at<=?
                ORDER BY spv.effective_at ASC, spv.version_no ASC
                """, (rs, i) -> new PlanAt(longOrNull(rs, "plan_version_id"), longOrNull(rs, "id"),
                longOrNull(rs, "version_no"), rs.getObject("planned_due_date", LocalDate.class),
                rs.getObject("effective_at", LocalDateTime.class), "FIRST_IN_CYCLE"),
                taskId, projectId, cutoff);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** D14：每个成果只保留截止时最后一条审核动作，且该动作须为 APPROVE。 */
    private List<ReviewAt> effectiveReviews(long taskId, LocalDateTime cutoff) {
        List<ReviewAt> all = jdbc.query("""
                SELECT id, evidence_id, action, quality_score, created_at FROM review_record
                WHERE task_id=? AND created_at<=? ORDER BY created_at, id
                """, (rs, i) -> new ReviewAt(rs.getLong("id"), rs.getLong("evidence_id"), rs.getString("action"),
                rs.getObject("quality_score") == null ? null : ((Number) rs.getObject("quality_score")).intValue(),
                rs.getObject("created_at", LocalDateTime.class)), taskId, cutoff);
        Map<Long, ReviewAt> latestByEvidence = new LinkedHashMap<>();
        for (ReviewAt r : all) latestByEvidence.put(r.evidenceId(), r);
        List<ReviewAt> effective = new ArrayList<>();
        for (ReviewAt r : latestByEvidence.values()) {
            if ("APPROVE".equals(r.action())) effective.add(r);
        }
        effective.sort(Comparator.comparingLong(ReviewAt::id));
        return effective;
    }

    /**
     * D13：截止时的核对历史优先；无核对历史时回退到工作记录当前核对状态。
     * 同时取出该次核对绑定的版本与截止时最新的修订版本，用于判定「待核对修订不得沿用旧结论」。
     */
    private List<LogAt> logsAt(long taskId, long authorAccountId, LocalDateTime cutoff) {
        return jdbc.query("""
                SELECT w.id, w.verify_status, w.verified_at,
                       (SELECT v.status FROM work_log_verification v
                         WHERE v.work_log_id=w.id AND v.verified_at<=?
                         ORDER BY v.verified_at DESC, v.id DESC LIMIT 1) AS asof_status,
                       (SELECT v.id FROM work_log_verification v
                         WHERE v.work_log_id=w.id AND v.verified_at<=?
                         ORDER BY v.verified_at DESC, v.id DESC LIMIT 1) AS asof_id,
                       (SELECT v.work_log_version FROM work_log_verification v
                         WHERE v.work_log_id=w.id AND v.verified_at<=?
                         ORDER BY v.verified_at DESC, v.id DESC LIMIT 1) AS asof_verified_version,
                       (SELECT MAX(r.version_no) FROM work_log_revision r
                         WHERE r.work_log_id=w.id AND r.edited_at<=?) AS asof_revision_version
                FROM work_log w
                WHERE w.task_id=? AND w.author_id=? AND w.created_at<=?
                ORDER BY w.id
                """, (rs, i) -> new LogAt(rs.getLong("id"), rs.getString("asof_status"),
                longOrNull(rs, "asof_id"), longOrNull(rs, "asof_verified_version"),
                longOrNull(rs, "asof_revision_version"), rs.getString("verify_status"),
                rs.getObject("verified_at", LocalDateTime.class)),
                cutoff, cutoff, cutoff, cutoff, taskId, authorAccountId, cutoff);
    }

    private record CycleCfg(String indicatorsJson, int scaleMin, int scaleMax) {}

    private Contribution.PeerFact collectPeer(long cycleId, long memberId, int minValidReviews,
                                              String algorithmVersion, LocalDateTime cutoff) {
        CycleCfg cycle = jdbc.query("SELECT indicators_json,scale_min,scale_max FROM review_cycle WHERE id=?",
                (rs, i) -> new CycleCfg(rs.getString("indicators_json"), rs.getInt("scale_min"), rs.getInt("scale_max")),
                cycleId).stream().findFirst().orElseThrow();
        List<String> indicators = mapper.readValue(cycle.indicatorsJson(), new TypeReference<List<String>>() {});
        boolean p4 = Contribution.ALGORITHM_P4_V1.equals(algorithmVersion);
        PeerAggregate agg = peerAggregate(cycleId, memberId, indicators.size(), cutoff);
        // D10：整数策略要求原始分均为整数；允许小数的量表不得绑定 P4_V1。
        boolean compatible = p4
                && new HashSet<>(indicators).equals(new HashSet<>(Contribution.P4_V1_DIMENSIONS))
                && indicators.size() == 4
                && cycle.scaleMin() == 1 && cycle.scaleMax() == 5
                && agg.integral();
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
