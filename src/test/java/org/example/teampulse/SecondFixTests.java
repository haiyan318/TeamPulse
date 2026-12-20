package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * PR #7 第二轮复测（cb51701）缺陷的回归测试：D02/D04/D05/D10/D11/D13/D15/D17/D20/D24/D25。
 * 夹具补齐完整的计划基线、分工、状态与核对历史，使断言只针对缺陷本身。
 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class SecondFixTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}
    record Ctx(long pid, long cycleId, long ruleId, long m1, long m2, long account1, long team) {}

    static final String PARAMS = "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\","
            + "\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}";
    static final String CUTOFF = "2026-10-22 18:00:00";

    String baseUrl() { return "http://127.0.0.1:" + env.getRequiredProperty("local.server.port") + "/api"; }

    JsonNode rawCall(Actor actor, String method, String path, Object body, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(baseUrl() + path)).header("Content-Type", "application/json");
        if (actor != null) req.header("Authorization", "Bearer " + actor.token);
        req.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        if (expected >= 0) assertEquals(expected, res.statusCode(), method + " " + path + " -> " + res.body());
        return mapper.readTree(res.body());
    }

    JsonNode call(Actor actor, String method, String path, Object body, int expected) throws Exception {
        return rawCall(actor, method, path, body, expected).get("data");
    }

    Actor actor(String role) throws Exception {
        String name = "fx_" + UUID.randomUUID().toString().substring(0, 8);
        String pwd = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", pwd, "confirmPassword", pwd), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", pwd), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    Map<String, BigDecimal> weights() {
        Map<String, BigDecimal> w = new HashMap<>();
        w.put("TASK_COMPLETION", new BigDecimal("0.25"));
        w.put("ONTIME_COMPLETION", new BigDecimal("0.20"));
        w.put("VALID_RECORD", new BigDecimal("0.15"));
        w.put("EVIDENCE_QUALITY", new BigDecimal("0.20"));
        w.put("PEER_REVIEW", new BigDecimal("0.10"));
        w.put("TASK_DIFFICULTY", new BigDecimal("0.10"));
        return w;
    }

    Ctx fixture(Actor teacher, Actor a, Actor b) throws Exception {
        long cid = call(teacher, "POST", "/courses", Map.of("name", "回归课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "回归项目", "goal", "PR7", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(a.username, b.username)), 200);
        long team = t.get("id").asLong();
        long m1 = t.at("/members/0/id").asLong();
        long m2 = t.at("/members/1/id").asLong();
        long account1 = t.at("/members/0/accountId").asLong();
        var cyc = call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles",
                Map.of("name", "10月互评", "startAt", "2026-01-01 00:00:00", "endAt", "2027-12-31 00:00:00",
                        "teamIds", List.of(team),
                        "indicators", List.of("协作配合", "沟通响应", "成果质量", "责任承担"),
                        "scaleMin", 1, "scaleMax", 5, "minValidReviews", 1, "visibility", "TEACHER",
                        "scoreStep", 1), 200);
        long cycleId = cyc.get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles/" + cycleId + "/open", null, 200);
        var rule = call(teacher, "POST", "/projects/" + pid + "/contributions/rules",
                Map.of("name", "候选规则", "cycleId", cycleId, "algorithmVersion", "P4_V1",
                        "dataCutoff", CUTOFF, "weights", weights(), "paramsJson", PARAMS), 200);
        long ruleId = rule.get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/contributions/rules/" + ruleId + "/activate", null, 200);
        return new Ctx(pid, cycleId, ruleId, m1, m2, account1, team);
    }

    long insertReturningId(String sql, Object... values) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(conn -> {
            var ps = conn.prepareStatement(sql, new String[]{"id"});
            for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
            return ps;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    /** 完整夹具：任务 + 分工 + 状态历史 + 成果 + 完成审核 + 有效工作记录。 */
    long seedTask(Ctx c, Actor teacher, String name, String createdAt, String dueDate, Integer quality) {
        String rk = "seed-" + UUID.randomUUID();
        long task = insertReturningId("""
                INSERT INTO task(project_id,team_id,name,description,priority,difficulty,est_hours,
                    start_date,due_date,owner_id,status,created_by,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, c.pid(), c.team(), name, "回归测试", 2, 3, 4.0,
                java.sql.Date.valueOf(createdAt.substring(0, 10)), java.sql.Date.valueOf(dueDate),
                c.m1(), "DONE", teacher.id(), rk, "h" + rk, createdAt);
        jdbc.update("INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)"
                + " VALUES (?,?,true,1,?,?,3)", task, c.m1(), createdAt, teacher.id());
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'REVIEWING','DONE','test',?,'2026-10-09 10:00:00',2)", task, teacher.id());
        String erk = "ev-" + UUID.randomUUID();
        long evidence = insertReturningId("""
                INSERT INTO evidence(task_id,version_no,submitter_id,title,summary,kind,status,request_key,request_hash,created_at,submitted_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, task, 1, c.account1(), "成果", "已完成", "LINK", "APPROVED",
                erk, "h" + erk, "2026-10-08 10:00:00", "2026-10-08 10:00:00");
        jdbc.update("""
                INSERT INTO review_record(task_id,evidence_id,evidence_version,action,reviewer_id,quality_score,task_row_version,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, task, evidence, 1, "APPROVE", teacher.id(), quality, 1, "2026-10-09 10:00:00");
        String wrk = "wl-" + UUID.randomUUID();
        long log = insertReturningId("""
                INSERT INTO work_log(task_id,author_id,content,hours_spent,problems,next_plan,verify_status,verified_by,verified_at,request_key,request_hash,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, task, c.account1(), "完成开发", 4.0, "无", "无", "VERIFIED", teacher.id(),
                "2026-10-08 10:00:00", wrk, "h" + wrk, "2026-10-08 10:00:00", "2026-10-08 10:00:00");
        jdbc.update("INSERT INTO work_log_revision(work_log_id,version_no,content,hours_spent,problems,next_plan,editor_id,edited_at)"
                + " VALUES (?,1,'完成开发',4.0,'无','无',?,'2026-10-08 10:00:00')", log, c.account1());
        jdbc.update("INSERT INTO work_log_verification(work_log_id,work_log_version,status,verifier_id,verified_at)"
                + " VALUES (?,1,'VERIFIED',?,'2026-10-08 10:00:00')", log, teacher.id());
        return task;
    }

    void seedPeer(Ctx c) {
        long sub = insertReturningId("""
                INSERT INTO peer_review_submission(cycle_id,project_id,reviewer_id,reviewee_id,comment,request_key,payload_hash,submitted_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, c.cycleId(), c.pid(), c.m2(), c.m1(), "积极", "pr-" + UUID.randomUUID(),
                "ph" + UUID.randomUUID(), "2026-10-15 10:00:00");
        int[] scores = {5, 5, 4, 4};
        String[] dims = {"协作配合", "沟通响应", "成果质量", "责任承担"};
        for (int i = 0; i < 4; i++) {
            jdbc.update("INSERT INTO peer_review(submission_id,indicator_code,score) VALUES (?,?,?)", sub, dims[i], scores[i]);
        }
    }

    void seedPlan(Ctx c, Actor teacher, String effectiveAt, String plannedDue) {
        long plan = insertReturningId(
                "INSERT INTO schedule_plan_version(project_id,version_no,effective_at,created_by) VALUES (?,1,?,?)",
                c.pid(), effectiveAt, teacher.id());
        jdbc.update("""
                INSERT INTO schedule_plan_item(plan_version_id,project_id,task_id,planned_start_date,planned_due_date,planned_days,est_hours_snapshot)
                SELECT ?,project_id,id,'2026-10-01',?,6,4 FROM task WHERE project_id=?
                """, plan, plannedDue, c.pid());
    }

    Ctx seeded(Actor teacher) throws Exception {
        var c = fixture(teacher, actor("STUDENT"), actor("STUDENT"));
        seedTask(c, teacher, "任务甲", "2026-10-01 00:00:00", "2026-10-10", 4);
        seedPeer(c);
        seedPlan(c, teacher, "2026-10-01 00:00:00", "2026-10-10");
        return c;
    }

    String path(Ctx c) { return "/projects/" + c.pid() + "/contributions"; }

    JsonNode make(Actor t, Ctx c, String key, String cutoff) throws Exception {
        return call(t, "POST", path(c) + "/generate", Map.of("cycleId", c.cycleId(), "memberId", c.m1(),
                "ruleVersionId", c.ruleId(), "dataCutoff", cutoff, "requestKey", key), 200);
    }

    JsonNode facts(Actor t, Ctx c, String cutoff) throws Exception {
        var s = call(t, "POST", path(c) + "/snapshots", Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(),
                "memberId", c.m1(), "dataCutoff", cutoff), 200);
        return mapper.readTree(s.get("factsJson").asString());
    }

    static JsonNode item(JsonNode gen, String code) {
        for (JsonNode it : gen.get("scores")) {
            if (code.equals(it.get("indicatorCode").asString())) return it;
        }
        throw new AssertionError("缺少指标 " + code);
    }

    // ---------- D02 ----------

    @Test void d02AllPlanMissingIsMissingNotNotApplicable() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        jdbc.update("UPDATE schedule_plan_version SET effective_at='2026-11-01 00:00:00' WHERE project_id=?", c.pid());
        var g = make(t, c, "no-plan", CUTOFF);
        assertEquals("MISSING", item(g, "ONTIME_COMPLETION").get("state").asString(), "D02 全缺基线须记 MISSING");
        assertEquals("DATA_INSUFFICIENT", g.at("/result/status").asString());
    }

    @Test void d02MixedBaselineBlocksInsteadOfIgnoringMissingTask() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        // 第二个任务没有计划基线：按时项不得忽略它直接给出 100。
        seedTask(c, t, "任务乙", "2026-10-02 00:00:00", "2026-10-12", 4);
        var g = make(t, c, "mixed", CUTOFF);
        assertEquals("MISSING", item(g, "ONTIME_COMPLETION").get("state").asString(), "D02 混合基线须记 MISSING");
        assertEquals("DATA_INSUFFICIENT", g.at("/result/status").asString());
        assertTrue(g.at("/result/refScore").isNull(), "D02 正权重缺项时总分为空");
    }

    // ---------- D05 ----------

    @Test void d05ChangedCutoffCannotReplaceWorkVersion() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        var one = make(t, c, "first", CUTOFF);
        var two = make(t, c, "other", "2026-10-22 17:59:00");
        assertEquals(one.at("/result/id").asLong(), two.at("/result/id").asLong(), "D05 换截止不得新增版本");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM contribution_result WHERE project_id=? AND member_id=?",
                Integer.class, c.pid(), c.m1()));
    }

    @Test void d05ReplayReturnsFirstSuccessEvenAfterRuleReplaced() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        var one = make(t, c, "keep", CUTOFF);
        // 替换规则后再用原键重放：必须返回首次成功的响应，而不是 400。
        var rule2 = call(t, "POST", path(c) + "/rules", Map.of("name", "替换规则", "cycleId", c.cycleId(),
                "algorithmVersion", "P4_V1", "dataCutoff", CUTOFF, "weights", weights(), "paramsJson", PARAMS), 200);
        call(t, "POST", path(c) + "/rules/" + rule2.get("id").asLong() + "/activate", null, 200);
        var replay = call(t, "POST", path(c) + "/generate", Map.of("cycleId", c.cycleId(), "memberId", c.m1(),
                "ruleVersionId", rule2.get("id").asLong(), "dataCutoff", CUTOFF, "requestKey", "keep"), 200);
        assertEquals(one.at("/result/id").asLong(), replay.at("/result/id").asLong(), "D05 已成功的键必须回放");
    }

    // ---------- D13 ----------

    @Test void d13PendingRevisionNotCoveredByOldVerification() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        long log = jdbc.queryForObject(
                "SELECT w.id FROM work_log w JOIN task k ON k.id=w.task_id WHERE k.project_id=?",
                Long.class, c.pid());
        // 截止前已修订成 v2（待核对），旧核对只绑定 v1：不得沿用旧结论。
        jdbc.update("INSERT INTO work_log_revision(work_log_id,version_no,content,hours_spent,problems,next_plan,editor_id,edited_at)"
                + " VALUES (?,2,'new',3,'','',?,'2026-10-13 10:00:00')", log, c.account1());
        jdbc.update("UPDATE work_log SET current_version=2, verify_status='PENDING', verified_at=NULL WHERE id=?", log);
        assertFalse(facts(t, c, CUTOFF).at("/tasks/0/hasValidRecord").asBoolean(), "D13 待核对修订不得沿用旧结论");
    }

    // ---------- D15 ----------

    @Test void d15TwoApprovedEvidencesOneWithoutQualityBlocks() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        long task = jdbc.queryForObject("SELECT id FROM task WHERE project_id=?", Long.class, c.pid());
        long second = insertReturningId("""
                INSERT INTO evidence(task_id,version_no,submitter_id,title,summary,kind,status,request_key,request_hash,created_at,submitted_at)
                VALUES (?,2,?,'second','work','LINK','APPROVED','q2-' || ?, 'x','2026-10-08','2026-10-08')
                """.replace("'q2-' || ?", "?"), task, c.account1(), UUID.randomUUID().toString());
        jdbc.update("INSERT INTO review_record(task_id,evidence_id,evidence_version,action,reviewer_id,quality_score,task_row_version,created_at)"
                + " VALUES (?,?,2,'APPROVE',?,NULL,2,'2026-10-09 10:00:00')", task, second, t.id());
        var g = make(t, c, "two", CUTOFF);
        assertEquals("DATA_INSUFFICIENT", g.at("/result/status").asString(), "D15 任一必需评分对象缺分即阻断");
        assertEquals("MISSING", item(g, "EVIDENCE_QUALITY").get("state").asString());
    }

    // ---------- D10 ----------

    @Test void d10CycleStepRejectsDecimalScore() throws Exception {
        var t = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(t, a, b);
        var body = new HashMap<String, Object>();
        body.put("cycleId", c.cycleId());
        body.put("teamId", c.team());
        body.put("revieweeId", c.m1());
        body.put("comment", "小数");
        body.put("requestKey", "dec-" + UUID.randomUUID());
        body.put("scores", List.of("协作配合", "沟通响应", "成果质量", "责任承担").stream()
                .map(code -> Map.of("indicatorCode", code, "score", new BigDecimal("4.5"))).toList());
        var res = rawCall(b, "POST", "/projects/" + c.pid() + "/peer-reviews/submit", body, 400);
        assertNotEquals("OK", res.get("code").asString(), "D10 整数步长必须拒绝小数原始分");
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM peer_review_submission WHERE cycle_id=?", Integer.class, c.cycleId()));
    }

    // ---------- D11 / D24 ----------

    @Test void d11ConcurrentSameKeyReturnsSameSubmissionId() throws Exception {
        var t = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(t, a, b);
        var body = new HashMap<String, Object>();
        body.put("cycleId", c.cycleId());
        body.put("teamId", c.team());
        body.put("revieweeId", c.m1());
        body.put("comment", "并发");
        body.put("requestKey", "same-" + UUID.randomUUID());
        body.put("scores", List.of("协作配合", "沟通响应", "成果质量", "责任承担").stream()
                .map(code -> Map.<String, Object>of("indicatorCode", code, "score", 4)).toList());

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<JsonNode>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> rawCall(b, "POST",
                    "/projects/" + c.pid() + "/peer-reviews/submit", body, -1)));
        }
        Set<Long> ids = new HashSet<>();
        for (Future<JsonNode> f : futures) {
            JsonNode res = f.get(30, TimeUnit.SECONDS);
            assertEquals("OK", res.get("code").asString(), "D11 同键同载荷必须全部成功：" + res);
            ids.add(res.at("/data/submissionId").asLong());
        }
        pool.shutdown();
        assertEquals(1, ids.size(), "D11 并发同键同载荷须返回同一提交号");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM peer_review_submission WHERE cycle_id=?", Integer.class, c.cycleId()));
    }

    @Test void d24FreshKeySameContentRejectedAfterWindowClosed() throws Exception {
        var t = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(t, a, b);
        var body = new HashMap<String, Object>();
        body.put("cycleId", c.cycleId());
        body.put("teamId", c.team());
        body.put("revieweeId", c.m1());
        body.put("comment", "same");
        body.put("requestKey", "A-" + UUID.randomUUID());
        body.put("scores", List.of("协作配合", "沟通响应", "成果质量", "责任承担").stream()
                .map(code -> Map.<String, Object>of("indicatorCode", code, "score", 4)).toList());
        String submit = "/projects/" + c.pid() + "/peer-reviews/submit";
        var ok = call(b, "POST", submit, body, 200);

        jdbc.update("UPDATE review_cycle SET end_at='2026-10-22 18:00:00' WHERE id=?", c.cycleId());
        // 原键重放仍应成功并返回原提交号
        assertEquals(ok.get("submissionId").asLong(),
                call(b, "POST", submit, body, 200).get("submissionId").asLong());
        // 新键同内容必须按窗口与业务唯一性拒绝，不得回放旧提交
        body.put("requestKey", "B-" + UUID.randomUUID());
        var rejected = rawCall(b, "POST", submit, body, -1);
        assertNotEquals("OK", rejected.get("code").asString(), "D24 新键同内容必须拒绝");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM peer_review_submission WHERE cycle_id=?", Integer.class, c.cycleId()));
    }

    // ---------- D17 ----------

    @Test void d17RequiredParamsRejectedByAlgorithmVersion() throws Exception {
        var t = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        long cid = call(t, "POST", "/courses", Map.of("name", "参数课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(t, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "参数项目", "goal", "PR7", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var team = call(t, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(a.username, b.username)), 200);
        var cyc = call(t, "POST", "/projects/" + pid + "/peer-reviews/cycles",
                Map.of("name", "周期", "startAt", "2026-01-01 00:00:00", "endAt", "2027-12-31 00:00:00",
                        "teamIds", List.of(team.get("id").asLong()),
                        "indicators", List.of("协作配合", "沟通响应", "成果质量", "责任承担"),
                        "scaleMin", 1, "scaleMax", 5, "minValidReviews", 1, "visibility", "TEACHER", "scoreStep", 1), 200);
        long cycleId = cyc.get("id").asLong();

        for (String bad : List.of("{}", "{\"unrelated\":1}", "{\"planAsOf\":\"CYCLE_START\"}")) {
            var res = rawCall(t, "POST", "/projects/" + pid + "/contributions/rules",
                    Map.of("name", "缺参规则", "cycleId", cycleId, "algorithmVersion", "P4_V1",
                            "dataCutoff", CUTOFF, "weights", weights(), "paramsJson", bad), 400);
            assertNotEquals("OK", res.get("code").asString(), "D17 缺必需参数必须拒绝：" + bad);
        }
        var bad = rawCall(t, "POST", "/projects/" + pid + "/contributions/rules",
                Map.of("name", "非法取值", "cycleId", cycleId, "algorithmVersion", "P4_V1",
                        "dataCutoff", CUTOFF, "weights", weights(),
                        "paramsJson", PARAMS.replace("END_OF_DAY", "ANY_TIME")), 400);
        assertNotEquals("OK", bad.get("code").asString(), "D17 取值不在允许口径内必须拒绝");
    }

    // ---------- D20 ----------

    @Test void d20FixedReferenceCarriesPerMemberBasis() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        var gen = make(t, c, "pub", CUTOFF);
        assertEquals("DRAFT", gen.at("/result/status").asString());
        call(t, "POST", path(c) + "/publish?cycleId=" + c.cycleId() + "&resultId="
                + gen.at("/result/id").asLong() + "&memberId=" + c.m1() + "&requestKey=pub-1", null, 200);

        var ref = call(t, "POST", path(c) + "/reports?cycleId=" + c.cycleId(), null, 200);
        assertEquals("FIXED", ref.get("mode").asString());
        assertNotNull(ref.get("scopeKey"), "D20 引用须带原范围标识");
        assertNotNull(ref.get("aggregationVersion"), "D20 引用须带聚合版本");
        assertEquals(1, ref.get("results").size(), "D20 引用须带逐人结果清单");
        var first = ref.at("/results/0");
        assertEquals(c.m1(), first.get("memberId").asLong());
        assertEquals(c.ruleId(), first.get("ruleVersionId").asLong(), "D20 须记录该结果实际所用规则");
        assertNotNull(first.get("dataCutoff"), "D20 须记录逐人数据截止");
        assertTrue(ref.get("denominatorMemberIds").size() > 0);

        var reread = call(t, "GET", path(c) + "/reports/" + ref.get("reportId").asString(), null, 200);
        assertEquals(ref.get("reportId").asString(), reread.at("/reference/reportId").asString());
        assertTrue(reread.get("reauthorized").asBoolean());
        assertEquals(1, reread.get("entries").size());
    }

    // ---------- D25 ----------

    @Test void d25LegacyReceiptsReplayWithoutNullPointer() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        var gen = make(t, c, "gen-legacy", CUTOFF);
        long resultId = gen.at("/result/id").asLong();

        // 用 d0a5f49 的精简回执格式覆盖，模拟旧库遗留数据。
        String legacyGen = mapper.writeValueAsString(Map.of(
                "resultId", resultId, "versionNo", gen.at("/result/versionNo").asInt(),
                "status", gen.at("/result/status").asString(),
                "refScore", "90.75", "displayScore", "90.8", "publishable", true, "reasonCode", ""));
        jdbc.update("UPDATE evaluation_write_request SET response_json=? WHERE project_id=? AND operation='CONTRIBUTION_GENERATE'",
                legacyGen, c.pid());
        var replay = call(t, "POST", path(c) + "/generate", Map.of("cycleId", c.cycleId(), "memberId", c.m1(),
                "ruleVersionId", c.ruleId(), "dataCutoff", CUTOFF, "requestKey", "gen-legacy"), 200);
        assertEquals(resultId, replay.at("/result/id").asLong(), "D25 旧生成回执必须可重放");
        assertEquals(6, replay.get("scores").size());

        call(t, "POST", path(c) + "/publish?cycleId=" + c.cycleId() + "&resultId=" + resultId
                + "&memberId=" + c.m1() + "&requestKey=pub-legacy", null, 200);
        jdbc.update("UPDATE evaluation_write_request SET response_json=? WHERE project_id=? AND operation='CONTRIBUTION_PUBLISH'",
                mapper.writeValueAsString(Map.of("resultId", String.valueOf(resultId))), c.pid());
        var pubAgain = call(t, "POST", path(c) + "/publish?cycleId=" + c.cycleId() + "&resultId=" + resultId
                + "&memberId=" + c.m1() + "&requestKey=pub-legacy", null, 200);
        assertEquals(resultId, pubAgain.get("resultId").asLong(), "D25 旧发布回执必须可重放");
    }

    // ---------- D04 ----------

    @Test void d04ActivateFirstAndSwitchKeepsSingleActiveRule() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        var rule2 = call(t, "POST", path(c) + "/rules", Map.of("name", "第二版", "cycleId", c.cycleId(),
                "algorithmVersion", "P4_V1", "dataCutoff", CUTOFF, "weights", weights(), "paramsJson", PARAMS), 200);
        call(t, "POST", path(c) + "/rules/" + rule2.get("id").asLong() + "/activate", null, 200);
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM rule_version WHERE project_id=? AND status='ACTIVE'",
                Integer.class, c.pid()), "D04 同一范围同一时点最多一套有效规则");
        assertEquals("DISABLED", jdbc.queryForObject(
                "SELECT status FROM rule_version WHERE id=?", String.class, c.ruleId()));
    }

    @Test
    void d13CancellationAfterCutoffKeepsCompletedTask() throws Exception {
        var teacher = actor("TEACHER");
        var c = seeded(teacher);
        long taskId = jdbc.queryForObject(
                "SELECT id FROM task WHERE project_id=?", Long.class, c.pid());
        long evidenceId = jdbc.queryForObject(
                "SELECT id FROM evidence WHERE task_id=?", Long.class, taskId);
        // 仅对齐 seeded() 测试样本的初始版本。后续状态走实际接口。
        jdbc.update("UPDATE task SET row_version=2 WHERE id=?", taskId);
        String task = "/projects/" + c.pid() + "/teams/" + c.team()
                + "/tasks/" + taskId;

        call(teacher, "POST", task + "/reviews/reopen",
                Map.of("taskRowVersion", 2, "reason", "复核成果"), 200);
        call(teacher, "POST", task + "/reviews/decision",
                Map.of("taskRowVersion", 3, "evidenceId", evidenceId,
                        "approved", false, "comment", "退回补充"), 200);
        call(teacher, "POST", task + "/status",
                Map.of("rowVersion", 4, "target", "CANCELLED",
                        "reason", "需求调整"), 200);

        var g = make(teacher, c, "d13-after-cancel", CUTOFF);
        String json = jdbc.queryForObject(
                "SELECT facts_json FROM input_snapshot WHERE id=?",
                String.class, g.at("/result/inputSnapshotId").asLong());
        var fact = mapper.readTree(json).at("/tasks/0");
        assertAll(
                () -> assertEquals("DONE", fact.get("status").asString()),
                () -> assertTrue(fact.get("completed").asBoolean()),
                () -> assertEquals("DRAFT", g.at("/result/status").asString()),
                () -> assertTrue(g.at("/result/refScore").isNumber()),
                () -> assertEquals("VALID",
                        item(g, "TASK_COMPLETION").get("state").asString())
        );
    }
}
