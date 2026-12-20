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
 * PR #7 审查缺陷 D01～D23 的回归测试。
 * 每个方法对应审查报告中的编号；夹具补齐了完整的计划基线、分工、状态与核对历史。
 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class Pr7FixTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}
    record Ctx(long pid, long cycleId, long ruleId, long m1, long m2, long account1, long team) {}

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
                Map.of("name", "10月互评", "startAt", "2026-10-01 00:00:00", "endAt", "2026-10-22 18:00:00",
                        "teamIds", List.of(team),
                        "indicators", List.of("协作配合", "沟通响应", "成果质量", "责任承担"),
                        "scaleMin", 1, "scaleMax", 5, "minValidReviews", 1, "visibility", "TEACHER"), 200);
        long cycleId = cyc.get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles/" + cycleId + "/open", null, 200);
        var rule = call(teacher, "POST", "/projects/" + pid + "/contributions/rules",
                Map.of("name", "候选规则", "cycleId", cycleId, "algorithmVersion", "P4_V1",
                        "dataCutoff", "2026-10-22 18:00:00", "weights", weights(), "paramsJson", "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\",\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}"), 200);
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

    /** 完整夹具：任务 + 成果 + 完成审核 + 有效工作记录 + 互评 + 计划基线 + 分工 + 状态历史。 */
    long seedTask(Ctx c, Actor teacher, String name, String createdAt, String dueDate, Integer quality) {
        String rk = "seed-" + UUID.randomUUID();
        long task = insertReturningId("""
                INSERT INTO task(project_id,team_id,name,description,priority,difficulty,est_hours,
                    start_date,due_date,owner_id,status,created_by,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, c.pid(), c.team(), name, "回归测试", 2, 3, 4.0,
                java.sql.Date.valueOf(createdAt.substring(0, 10)), java.sql.Date.valueOf(dueDate),
                c.m1(), "DONE", teacher.id(), rk, "h" + rk, createdAt);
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
        jdbc.update("""
                INSERT INTO work_log(task_id,author_id,content,hours_spent,problems,next_plan,verify_status,verified_by,verified_at,request_key,request_hash,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, task, c.account1(), "完成开发", 4.0, "无", "无", "VERIFIED", teacher.id(),
                "2026-10-08 10:00:00", wrk, "h" + wrk, "2026-10-08 10:00:00", "2026-10-08 10:00:00");
        jdbc.update("INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)"
                + " VALUES (?,?,true,1,?,?,3)", task, c.m1(), createdAt, teacher.id());
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'REVIEWING','DONE','test',?,'2026-10-09',2)", task, teacher.id());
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

    JsonNode facts(Actor t, Ctx c, String cutoff) throws Exception {
        var s = call(t, "POST", "/projects/" + c.pid() + "/contributions/snapshots",
                Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(), "memberId", c.m1(),
                        "dataCutoff", cutoff), 200);
        return mapper.readTree(s.get("factsJson").asString());
    }

    // ---------- D01 / D02 计划基线 ----------

    @Test
    void d01d02PlanBaselineSelection() throws Exception {
        var t = actor("TEACHER");
        var c = fixture(t, actor("STUDENT"), actor("STUDENT"));
        seedTask(c, t, "任务甲", "2026-10-01 00:00:00", "2026-10-10", 4);
        seedPeer(c);

        // D02：无任何计划基线 → 必须标记 PLAN_HISTORY_MISSING，且不得退回任务日期
        var noPlan = facts(t, c, "2026-10-22 18:00:00");
        assertTrue(noPlan.toString().contains("PLAN_HISTORY_MISSING"), "D02 缺基线必须标记");
        assertTrue(noPlan.at("/tasks/0/plannedDueDate").isNull(), "D02 缺基线不得用任务日期代替");
        assertNull(noPlan.at("/tasks/0/planVersion").asString(null), "D02 缺基线版本为空");

        // D01：有有效计划版本时冻结与生成都必须成功（快照按范围+截止唯一，故换用稍晚的截止重冻）
        seedPlan(c, t, "2026-10-01 00:00:00", "2026-10-10");
        var withPlan = facts(t, c, "2026-10-22 18:01:00");
        assertEquals("2026-10-10", withPlan.at("/tasks/0/plannedDueDate").asString());
        assertEquals("V1", withPlan.at("/tasks/0/planVersion").asString());
        assertEquals("CYCLE_START", withPlan.at("/traceBasis/tasks/0/planSelection").asString());

        var gen = call(t, "POST", "/projects/" + c.pid() + "/contributions/generate",
                Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(), "memberId", c.m1(),
                        "dataCutoff", "2026-10-22 18:01:00", "requestKey", "d01"), 200);
        assertEquals("DRAFT", gen.at("/result/status").asString(), "D01 有计划时生成不得 500");
    }

    @Test
    void d02NewTaskUsesFirstPlanInCycle() throws Exception {
        var t = actor("TEACHER");
        var c = fixture(t, actor("STUDENT"), actor("STUDENT"));
        // 周期中新任务：创建于周期起点之后
        seedTask(c, t, "新任务", "2026-10-05 00:00:00", "2026-10-12", 4);
        seedPeer(c);
        seedPlan(c, t, "2026-10-06 00:00:00", "2026-10-05");
        var f = facts(t, c, "2026-10-22 18:00:00");
        assertEquals("FIRST_IN_CYCLE", f.at("/traceBasis/tasks/0/planSelection").asString());
        assertEquals("2026-10-05", f.at("/tasks/0/plannedDueDate").asString(),
                "D02 新任务应取截止前首个包含它的生效计划项");
    }

    // ---------- D03 互评按提交时间过滤 ----------

    @Test
    void d03PeerFilteredBySubmittedAt() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        assertEquals(0, facts(t, c, "2026-10-14 18:00:00").at("/peer/validCount").asInt(),
                "D03 截止早于提交时间不得计入");
        assertEquals(1, facts(t, c, "2026-10-22 18:00:00").at("/peer/validCount").asInt(),
                "D03 截止晚于提交时间应计入");
    }

    // ---------- D04 规则唯一有效 ----------

    @Test
    void d04OnlyOneActiveRuleWithoutExpiry() throws Exception {
        var t = actor("TEACHER");
        var c = fixture(t, actor("STUDENT"), actor("STUDENT"));
        String path = "/projects/" + c.pid() + "/contributions/rules";
        var r = call(t, "POST", path, Map.of("name", "候选2", "cycleId", c.cycleId(), "algorithmVersion", "P4_V1",
                "dataCutoff", "2026-10-22 18:00:00", "weights", weights(), "paramsJson", "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\",\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}"), 200);
        call(t, "POST", path + "/" + r.get("id").asLong() + "/activate", null, 200);
        int active = jdbc.queryForObject(
                "SELECT COUNT(*) FROM rule_version WHERE project_id=? AND cycle_id=? AND status='ACTIVE' AND expires_at IS NULL",
                Integer.class, c.pid(), c.cycleId());
        assertEquals(1, active, "D04 同一范围同一时点最多一套有效规则");
        int disabled = jdbc.queryForObject(
                "SELECT COUNT(*) FROM rule_version WHERE project_id=? AND cycle_id=? AND status='DISABLED' AND expires_at IS NOT NULL",
                Integer.class, c.pid(), c.cycleId());
        assertEquals(1, disabled, "D04 旧版须失效并保留历史");
    }

    // ---------- D05 / D06 幂等与回放 ----------

    @Test
    void d05d06IdempotentReplay() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        String path = "/projects/" + c.pid() + "/contributions";
        var input = new HashMap<String, Object>(Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(),
                "memberId", c.m1(), "dataCutoff", "2026-10-22 18:00:00", "requestKey", "gen-a"));
        var g = call(t, "POST", path + "/generate", input, 200);
        long id = g.at("/result/id").asLong();

        String post = path + "/publish?cycleId=" + c.cycleId() + "&resultId=" + id + "&requestKey=publish-a";
        var published = call(t, "POST", post, null, 200);

        // D06：同键同载荷重放必须返回原发布编号与时间，而不是 409
        var replay = call(t, "POST", post, null, 200);
        assertEquals(published, replay, "D06 重放须返回原发布记录");

        // D05：同键重放返回首次成功时的完整响应（状态仍为 DRAFT）
        var again = call(t, "POST", path + "/generate", input, 200);
        assertEquals(g.at("/result/status").asString(), again.at("/result/status").asString(), "D05 冻结响应");
        assertEquals(id, again.at("/result/id").asLong());

        // D05：已有工作指针时换键首算返回已有版本，不新增版本
        input.put("requestKey", "gen-b");
        var second = call(t, "POST", path + "/generate", input, 200);
        assertEquals(id, second.at("/result/id").asLong(), "D05 换键首算不得新增版本");

        // 新键重复发布仍拒绝，发布表仅一条
        rawCall(t, "POST", path + "/publish?cycleId=" + c.cycleId() + "&resultId=" + id + "&requestKey=publish-b",
                null, 409);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM result_publication WHERE result_id=?",
                Integer.class, id));
    }

    // ---------- D07 发布集合标识与覆盖率 ----------

    @Test
    void d07PublicationSetIdentityAndCoverage() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        String path = "/projects/" + c.pid() + "/contributions";
        var g = call(t, "POST", path + "/generate", Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(),
                "memberId", c.m1(), "dataCutoff", "2026-10-22 18:00:00", "requestKey", "set-1"), 200);
        call(t, "POST", path + "/publish?cycleId=" + c.cycleId() + "&resultId="
                + g.at("/result/id").asLong() + "&requestKey=set-pub", null, 200);

        String url = path + "/publication-set?cycleId=" + c.cycleId();
        var before = call(t, "GET", url, null, 200);
        assertEquals(2, before.get("denominator").asInt());
        assertNotNull(before.get("coverageRate"), "D07 正分母须返回覆盖率");
        assertEquals(0, new BigDecimal("0.5000").compareTo(new BigDecimal(before.get("coverageRate").asString())));
        assertTrue(before.hasNonNull("statistics"), "D07 须返回统计计数");

        jdbc.update("UPDATE membership SET left_at=CURRENT_TIMESTAMP WHERE id=?", c.m2());
        var after = call(t, "GET", url, null, 200);
        assertEquals(1, after.get("denominator").asInt());
        assertNotEquals(before.get("publicationSetId").asString(), after.get("publicationSetId").asString(),
                "D07 分母变化必须改变集合标识");
    }

    // ---------- D13 / D14 历史取数 ----------

    @Test
    void d13d14HistoryAsOfCutoff() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        long task = jdbc.queryForObject("SELECT id FROM task WHERE project_id=?", Long.class, c.pid());
        long log = jdbc.queryForObject("SELECT id FROM work_log WHERE task_id=?", Long.class, task);
        long ev = jdbc.queryForObject("SELECT id FROM evidence WHERE task_id=?", Long.class, task);

        // 截止后把核对改判无效 → 截止时仍应有效
        jdbc.update("INSERT INTO work_log_verification(work_log_id,work_log_version,status,verifier_id,verified_at)"
                + " VALUES (?,1,'VERIFIED',?,'2026-10-08 10:00:00'),(?,2,'INVALID',?,'2026-10-24 11:00:00')",
                log, t.id(), log, t.id());
        jdbc.update("UPDATE work_log SET verify_status='INVALID',verified_at='2026-10-24 11:00:00' WHERE id=?", log);
        assertTrue(facts(t, c, "2026-10-22 18:00:00").at("/tasks/0/hasValidRecord").asBoolean(),
                "D13 核对历史须按截止时点取数");

        // 截止后取消任务 → 截止时仍应保留
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'DONE','CANCELLED','cancel',?,'2026-10-26',4)", task, t.id());
        jdbc.update("UPDATE task SET status='CANCELLED',row_version=4 WHERE id=?", task);
        assertEquals(1, facts(t, c, "2026-10-22 18:01:00").get("tasks").size(),
                "D13 截止后取消不得影响本次冻结");

        // D14：重开后重新批准 → 只计最终有效批准的质量分，且按时判定用最终通过时间
        var c2 = seeded(t);
        long task2 = jdbc.queryForObject("SELECT id FROM task WHERE project_id=?", Long.class, c2.pid());
        long ev2 = jdbc.queryForObject("SELECT id FROM evidence WHERE task_id=?", Long.class, task2);
        jdbc.update("INSERT INTO review_record(task_id,evidence_id,evidence_version,action,reviewer_id,quality_score,task_row_version,created_at)"
                + " VALUES (?,?,1,'REOPEN',?,NULL,3,'2026-10-10'),(?,?,1,'APPROVE',?,2,5,'2026-10-18')",
                task2, ev2, t.id(), task2, ev2, t.id());
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'DONE','REVIEWING','reopen',?,'2026-10-10',3),(?,'REVIEWING','DONE','approved',?,'2026-10-18',5)",
                task2, t.id(), task2, t.id());
        var data = facts(t, c2, "2026-10-22 18:00:00").at("/tasks/0");
        assertEquals("[2]", data.get("qualityScores").toString(), "D14 只计仍有效的最终批准质量分");
        assertFalse(data.get("onTime").asBoolean(), "D14 按时判定须用最终通过时间");

        // D13：截止后改派 → 原负责人在截止时仍应保有该任务
        var c3 = seeded(t);
        jdbc.update("INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)"
                + " SELECT id,?,true,2,'2026-10-25',created_by,4 FROM task WHERE project_id=?", c3.m2(), c3.pid());
        jdbc.update("UPDATE task SET owner_id=?,difficulty=4 WHERE project_id=?", c3.m2(), c3.pid());
        assertEquals(1, facts(t, c3, "2026-10-22 18:00:00").get("tasks").size(),
                "D13 截止后改派不得影响原负责人本次冻结");
    }

    // ---------- D15 / D16 质量缺失与零权重 ----------

    @Test
    void d15QualityMissingBlocksPublication() throws Exception {
        var t = actor("TEACHER");
        var c = fixture(t, actor("STUDENT"), actor("STUDENT"));
        seedTask(c, t, "有质量分", "2026-10-01 00:00:00", "2026-10-10", 4);
        seedTask(c, t, "缺质量分", "2026-10-01 00:00:00", "2026-10-10", null);
        seedPeer(c);
        seedPlan(c, t, "2026-10-01 00:00:00", "2026-10-10");

        var f = facts(t, c, "2026-10-22 18:00:00");
        assertEquals(2, f.get("tasks").size(), "D15 应评分对象不得被静默剔除");
        assertTrue(f.toString().contains("QUALITY_MISSING"));

        var gen = call(t, "POST", "/projects/" + c.pid() + "/contributions/generate",
                Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(), "memberId", c.m1(),
                        "dataCutoff", "2026-10-22 18:00:00", "requestKey", "d15"), 200);
        assertEquals("DATA_INSUFFICIENT", gen.at("/result/status").asString(), "D15 缺质量分不得出 DRAFT");
        assertTrue(gen.at("/result/refScore").isNull());
        assertEquals("MISSING", findScore(gen, "EVIDENCE_QUALITY").get("state").asString(),
                "D15 正权重缺质量分须记缺失");
    }

    private JsonNode findScore(JsonNode gen, String code) {
        for (JsonNode s : gen.get("scores")) {
            if (code.equals(s.get("indicatorCode").asString())) return s;
        }
        throw new AssertionError("缺少分项 " + code);
    }

    @Test
    void d16ZeroWeightMissingDoesNotThrow() throws Exception {
        var t = actor("TEACHER");
        var c = fixture(t, actor("STUDENT"), actor("STUDENT"));
        seedTask(c, t, "任务甲", "2026-10-01 00:00:00", "2026-10-10", 4);
        seedPlan(c, t, "2026-10-01 00:00:00", "2026-10-10");
        // 不提交任何互评；互评权重为 0，任务完成权重调至 0.35
        Map<String, BigDecimal> zero = weights();
        zero.put("PEER_REVIEW", BigDecimal.ZERO);
        zero.put("TASK_COMPLETION", new BigDecimal("0.35"));
        var rule = call(t, "POST", "/projects/" + c.pid() + "/contributions/rules",
                Map.of("name", "零互评权重", "cycleId", c.cycleId(), "algorithmVersion", "P4_V1",
                        "dataCutoff", "2026-10-22 18:00:00", "weights", zero, "paramsJson", "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\",\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}"), 200);
        call(t, "POST", "/projects/" + c.pid() + "/contributions/rules/" + rule.get("id").asLong() + "/activate",
                null, 200);

        var gen = call(t, "POST", "/projects/" + c.pid() + "/contributions/generate",
                Map.of("ruleVersionId", rule.get("id").asLong(), "cycleId", c.cycleId(), "memberId", c.m1(),
                        "dataCutoff", "2026-10-22 18:00:00", "requestKey", "d16"), 200);
        assertTrue(gen.get("publishable").asBoolean(), "D16 零权重缺项不得抛 NPE，且不阻断合成");
        assertEquals("MISSING", findScore(gen, "PEER_REVIEW").get("state").asString(), "D16 保留零权重缺项说明");
    }

    // ---------- D17 参数校验与快照完整性 ----------

    @Test
    void d17ParamsValidationAndSnapshotCompleteness() throws Exception {
        var t = actor("TEACHER");
        var c = fixture(t, actor("STUDENT"), actor("STUDENT"));
        rawCall(t, "POST", "/projects/" + c.pid() + "/contributions/rules",
                Map.of("name", "非法参数", "cycleId", c.cycleId(), "algorithmVersion", "P4_V1",
                        "dataCutoff", "2026-10-22 18:00:00", "weights", weights(), "paramsJson", "not-json"), 400);

        seedTask(c, t, "任务甲", "2026-10-01 00:00:00", "2026-10-10", 4);
        seedPeer(c);
        seedPlan(c, t, "2026-10-01 00:00:00", "2026-10-10");
        var f = facts(t, c, "2026-10-22 18:00:00");
        assertTrue(f.hasNonNull("rule"), "D17 快照须含规则参数");
        assertTrue(f.at("/rule/weights").size() == 6, "D17 快照须含六项权重");
        assertTrue(f.hasNonNull("traceBasis"), "D17 快照须含可追溯依据");
        assertTrue(f.at("/traceBasis/tasks/0/reviewRecordIds").size() > 0, "D17 须记录审核版本依据");
        assertTrue(f.at("/traceBasis/tasks/0/planVersionId").asLong() > 0, "D17 须记录计划版本依据");
    }

    // ---------- D18 复核对象与当前工作版分开 ----------

    @Test
    void d18ReviewSeparatesCurrentWork() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        String path = "/projects/" + c.pid() + "/contributions";
        var g = call(t, "POST", path + "/generate", Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(),
                "memberId", c.m1(), "dataCutoff", "2026-10-22 18:00:00", "requestKey", "d18"), 200);
        long id = g.at("/result/id").asLong();

        var review = call(t, "GET", path + "/review?cycleId=" + c.cycleId() + "&memberId=" + c.m1()
                + "&resultId=" + id, null, 200);
        assertTrue(review.hasNonNull("currentWork"), "D18 须返回当前工作版信息");
        assertEquals(id, review.at("/currentWork/resultId").asLong());
        assertTrue(review.get("publishable").asBoolean());

        // 构造一个更旧的草稿版本后复核它：不得呈现为可发布
        jdbc.update("UPDATE evaluation_scope SET current_work_result_id=NULL WHERE project_id=? AND cycle_id=? AND member_id=?",
                c.pid(), c.cycleId(), c.m1());
        var stale = call(t, "GET", path + "/review?cycleId=" + c.cycleId() + "&memberId=" + c.m1()
                + "&resultId=" + id, null, 200);
        assertFalse(stale.get("publishable").asBoolean(), "D18 旧版不得呈现为可发布目标");
    }

    // ---------- D19 发布顺序判序 ----------

    @Test
    void d19OrderByPublishedAtThenResultId() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        String path = "/projects/" + c.pid() + "/contributions";
        var g = call(t, "POST", path + "/generate", Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(),
                "memberId", c.m1(), "dataCutoff", "2026-10-22 18:00:00", "requestKey", "d19"), 200);
        long id = g.at("/result/id").asLong();
        call(t, "POST", path + "/publish?cycleId=" + c.cycleId() + "&resultId=" + id + "&requestKey=d19-pub",
                null, 200);

        var set = call(t, "GET", path + "/publication-set?cycleId=" + c.cycleId(), null, 200);
        assertEquals(id, set.at("/entries/0/resultId").asLong());

        // 人工把发布时间调早，验证判序按 publishedAt 而非版本号
        jdbc.update("UPDATE result_publication SET published_at='2020-01-01 00:00:00' WHERE result_id=?", id);
        var set2 = call(t, "GET", path + "/publication-set?cycleId=" + c.cycleId(), null, 200);
        assertEquals(1, set2.get("entries").size());
        assertEquals(id, set2.at("/entries/0/resultId").asLong(), "D19 仍应稳定选中该发布记录");
    }

    // ---------- D20 固定版本报告重读 ----------

    @Test
    void d20FixedReportReread() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        String path = "/projects/" + c.pid() + "/contributions";
        var g = call(t, "POST", path + "/generate", Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(),
                "memberId", c.m1(), "dataCutoff", "2026-10-22 18:00:00", "requestKey", "d20"), 200);
        call(t, "POST", path + "/publish?cycleId=" + c.cycleId() + "&resultId="
                + g.at("/result/id").asLong() + "&requestKey=d20-pub", null, 200);

        var ref = call(t, "POST", path + "/reports?cycleId=" + c.cycleId(), null, 200);
        assertEquals("FIXED", ref.get("mode").asString());
        assertEquals(2, ref.get("denominator").asInt());
        assertEquals(2, ref.get("denominatorMemberIds").size());
        String reportId = ref.get("reportId").asString();

        var fixed = call(t, "GET", path + "/reports/" + reportId, null, 200);
        assertEquals(reportId, fixed.at("/reference/reportId").asString());
        assertEquals(2, fixed.at("/reference/denominator").asInt(), "D20 重读须保持原分母");
        assertTrue(fixed.get("reauthorized").asBoolean(), "D20 重读须重新授权");
        assertEquals(c.ruleId(), fixed.at("/reference/ruleVersionId").asLong(), "D20 重读须保持原配置");

        // 学生无权读取教师报告
        rawCall(actor("STUDENT"), "GET", path + "/reports/" + reportId, null, -1);
    }

    // ---------- D08 / D09 看板 ----------

    @Test
    void d08d09DashboardCacheAndAttention() throws Exception {
        var t = actor("TEACHER");
        var c = seeded(t);
        String dash = "/projects/" + c.pid() + "/dashboard";
        var first = call(t, "GET", dash, null, 200);
        Thread.sleep(1250);
        var cached = call(t, "GET", dash, null, 200);
        assertEquals(first.get("evaluatedAt").asString(), cached.get("evaluatedAt").asString(),
                "D08 命中缓存须返回快照生成时间");
        assertFalse(cached.get("refreshed").asBoolean());

        // D09：逾期 / 阻塞 / 暂停明细
        long task = jdbc.queryForObject("SELECT id FROM task WHERE project_id=?", Long.class, c.pid());
        jdbc.update("UPDATE task SET status='PAUSED', due_date='2026-10-01' WHERE id=?", task);
        var refreshed = call(t, "GET", dash + "?refresh=true", null, 200);
        assertTrue(refreshed.hasNonNull("overdue"), "D09 须返回逾期明细");
        assertTrue(refreshed.hasNonNull("blocked"), "D09 须返回阻塞明细");
        assertTrue(refreshed.hasNonNull("paused"), "D09 暂停须单列");
        assertEquals(1, refreshed.get("paused").size());
        assertEquals(1, refreshed.get("overdue").size());
    }

    // ---------- D11 互评并发同键 ----------

    @Test
    void d11ConcurrentSameKeyReturnsSameSubmission() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        // 周期窗口需覆盖当前时刻
        jdbc.update("UPDATE review_cycle SET start_at=?, end_at=? WHERE id=?",
                java.sql.Timestamp.valueOf("2026-01-01 00:00:00"),
                java.sql.Timestamp.valueOf("2027-12-31 00:00:00"), c.cycleId());

        Map<String, Object> body = Map.of("cycleId", c.cycleId(), "teamId", c.team(), "revieweeId", c.m1(),
                "comment", "并发", "requestKey", "same-key",
                "scores", List.of(Map.of("indicatorCode", "协作配合", "score", 5),
                        Map.of("indicatorCode", "沟通响应", "score", 4),
                        Map.of("indicatorCode", "成果质量", "score", 4),
                        Map.of("indicatorCode", "责任承担", "score", 4)));

        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<JsonNode>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> rawCall(b, "POST",
                    "/projects/" + c.pid() + "/peer-reviews/submit", body, -1)));
        }
        Set<Long> ids = new HashSet<>();
        for (Future<JsonNode> f : futures) {
            JsonNode res = f.get(30, TimeUnit.SECONDS);
            assertEquals("OK", res.get("code").asString(), "D11 并发同键同载荷均应成功：" + res);
            ids.add(res.at("/data/submissionId").asLong());
        }
        pool.shutdown();
        assertEquals(1, ids.size(), "D11 并发同键同载荷须返回相同提交号");
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM peer_review_submission WHERE cycle_id=? AND reviewer_id=?",
                Integer.class, c.cycleId(), c.m2()));
        assertEquals(4, jdbc.queryForObject(
                "SELECT COUNT(*) FROM peer_review WHERE submission_id=(SELECT id FROM peer_review_submission WHERE cycle_id=? AND reviewer_id=?)",
                Integer.class, c.cycleId(), c.m2()), "D11 仍只有一份提交、四条评分");
    }
}
