package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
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

/** R16/R17：申诉申请、幂等、补证、裁决、修正版与发布联动。 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class AppealFlowTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    record Actor(String token, String username, long id) {}
    record Ctx(long pid, long courseId, long team, long m1, long m2, long account1, long cycleId, long ruleId) {}

    String baseUrl() { return "http://127.0.0.1:" + env.getRequiredProperty("local.server.port") + "/api"; }

    JsonNode rawCall(Actor actor, String method, String path, Object body, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(baseUrl() + path)).header("Content-Type", "application/json");
        if (actor != null) req.header("Authorization", "Bearer " + actor.token);
        req.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, res.statusCode(), method + " " + path + " -> " + res.body());
        return mapper.readTree(res.body());
    }

    JsonNode call(Actor actor, String method, String path, Object body, int expected) throws Exception {
        return rawCall(actor, method, path, body, expected).get("data");
    }

    Actor actor(String role) throws Exception {
        String name = "ap_" + UUID.randomUUID().toString().substring(0, 10);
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
        long cid = call(teacher, "POST", "/courses", Map.of("name", "申诉课", "term", "2026 秋"), 200)
                .get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "申诉项目", "goal", "R16", "startDate", "2026-10-01", "endDate", "2026-12-31",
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
                        "dataCutoff", "2026-10-22 18:00:00", "weights", weights(),
                        "paramsJson", "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\",\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}"), 200);
        long ruleId = rule.get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/contributions/rules/" + ruleId + "/activate", null, 200);
        return new Ctx(pid, cid, team, m1, m2, account1, cycleId, ruleId);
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

    void seedFacts(Ctx c, Actor teacher) {
        String rk = "seed-" + UUID.randomUUID();
        long task = insertReturningId("""
                INSERT INTO task(project_id,team_id,name,description,priority,difficulty,est_hours,
                    start_date,due_date,owner_id,status,created_by,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, c.pid(), c.team(), "任务甲", "申诉测试", 2, 3, 4.0,
                java.sql.Date.valueOf("2026-10-01"), java.sql.Date.valueOf("2026-10-10"),
                c.m1(), "DONE", teacher.id(), rk, "h" + rk, "2026-10-01 00:00:00");
        jdbc.update("INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)"
                + " VALUES (?,?,true,1,'2026-10-01 00:00:00',?,3)", task, c.m1(), teacher.id());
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
                """, task, evidence, 1, "APPROVE", teacher.id(), 4, 1, "2026-10-09 10:00:00");
        String wrk = "wl-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO work_log(task_id,author_id,content,hours_spent,problems,next_plan,verify_status,verified_by,verified_at,request_key,request_hash,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, task, c.account1(), "完成开发", 4.0, "无", "无", "VERIFIED", teacher.id(),
                "2026-10-08 10:00:00", wrk, "h" + wrk, "2026-10-08 10:00:00", "2026-10-08 10:00:00");
        long sub = insertReturningId("""
                INSERT INTO peer_review_submission(cycle_id,project_id,reviewer_id,reviewee_id,comment,request_key,payload_hash,submitted_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, c.cycleId(), c.pid(), c.m2(), c.m1(), "积极", "pr-" + UUID.randomUUID(),
                "ph" + UUID.randomUUID(), "2026-10-15 10:00:00");
        int[] scores = {5, 5, 4, 4};
        String[] dims = {"协作配合", "沟通响应", "成果质量", "责任承担"};
        for (int i = 0; i < 4; i++) {
            jdbc.update("INSERT INTO peer_review(submission_id,indicator_code,score) VALUES (?,?,?)",
                    sub, dims[i], scores[i]);
        }
        long plan = insertReturningId(
                "INSERT INTO schedule_plan_version(project_id,version_no,effective_at,created_by) VALUES (?,1,'2026-10-01 00:00:00',?)",
                c.pid(), teacher.id());
        jdbc.update("""
                INSERT INTO schedule_plan_item(plan_version_id,project_id,task_id,planned_start_date,planned_due_date,planned_days,est_hours_snapshot)
                SELECT ?,project_id,id,'2026-10-01','2026-10-10',6,4 FROM task WHERE project_id=?
                """, plan, c.pid());
    }

    long publishV1(Ctx c, Actor teacher) throws Exception {
        var gen = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/generate",
                Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(), "memberId", c.m1(),
                        "dataCutoff", "2026-10-22 18:00:00", "requestKey", "gen-" + UUID.randomUUID()), 200);
        long resultId = gen.at("/result/id").asLong();
        publishResult(c, teacher, resultId, "pub-" + UUID.randomUUID());
        return resultId;
    }

    void publishResult(Ctx c, Actor teacher, long resultId, String key) throws Exception {
        call(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId=" + c.cycleId()
                + "&resultId=" + resultId + "&memberId=" + c.m1() + "&requestKey=" + key, null, 200);
    }

    java.math.BigDecimal score(long resultId, String indicator) {
        return jdbc.queryForObject("SELECT score FROM indicator_score WHERE result_id=? AND indicator_code=?",
                java.math.BigDecimal.class, resultId, indicator);
    }

    Map<String, Object> appealBody(long resultId, String indicator, String reason, String requestKey) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("originalResultId", resultId);
        body.put("disputeType", indicator == null ? "OVERALL" : "INDICATOR");
        if (indicator != null) body.put("indicatorCode", indicator);
        body.put("reason", reason);
        body.put("materials", List.of(Map.of("kind", "TEXT", "title", "原始记录", "content", "提交时的原始材料")));
        body.put("requestKey", requestKey);
        return body;
    }

    JsonNode createAppeal(Actor student, Ctx c, long resultId, String indicator, String requestKey) throws Exception {
        return call(student, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, indicator, "对结果有异议", requestKey), 200);
    }

    JsonNode acceptAppeal(Actor teacher, Ctx c, long appealId, String key) throws Exception {
        return call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/accept",
                Map.of("comment", "受理", "expectedStatusVersion", 1, "requestKey", key), 200);
    }

    @Test
    void createIdempotencyDisputeDedupWindowAndSupplement() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long resultId = publishV1(c, teacher);

        var appeal = createAppeal(a, c, resultId, null, "appeal-1");
        long appealId = appeal.get("id").asLong();
        assertEquals("PENDING", appeal.get("status").asString());
        assertEquals(1, appeal.at("/evidence").size());
        assertTrue(appeal.at("/handles").isEmpty());
        assertTrue(appeal.at("/evidence/0/handleId").isNull());
        assertEquals(1, appeal.get("statusVersion").asInt());

        var replay = call(a, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, null, "对结果有异议", "appeal-1"), 200);
        assertEquals(appealId, replay.get("id").asLong());

        var sameDispute = call(a, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, null, "不同理由但同一争议", "appeal-2"), 200);
        assertEquals(appealId, sameDispute.get("id").asLong());
        assertEquals(1, sameDispute.at("/evidence").size());

        var accepted = acceptAppeal(teacher, c, appealId, "accept-1");
        assertEquals("PROCESSING", accepted.get("status").asString());
        assertEquals(2, accepted.get("statusVersion").asInt());

        String due = LocalDateTime.now().plusDays(1).format(FMT);
        var info = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/request-info",
                Map.of("comment", "请补充原始记录", "requiredMaterials", "原始记录",
                        "dueAt", due, "expectedStatusVersion", 2, "requestKey", "info-1"), 200);
        assertEquals("NEEDS_INFO", info.get("status").asString());
        assertEquals("原始记录", info.get("requiredMaterials").asString());
        assertEquals(3, info.get("statusVersion").asInt());

        // 非申请人不能补证，旧状态版本不能写入。
        rawCall(b, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/supplement",
                Map.of("comment", "代交", "expectedStatusVersion", 3, "requestKey", "bad-b",
                        "materials", List.of(Map.of("kind", "TEXT", "title", "代交", "content", "无权限"))), 403);
        rawCall(a, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/supplement",
                Map.of("comment", "旧版本", "expectedStatusVersion", 2, "requestKey", "old-version",
                        "materials", List.of(Map.of("kind", "TEXT", "title", "补证", "content", "旧版本"))), 409);

        var supplemented = call(a, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/supplement",
                Map.of("comment", "补充材料", "expectedStatusVersion", 3, "requestKey", "supp-1",
                        "materials", List.of(Map.of("kind", "TEXT", "title", "补充记录", "content", "补充内容"))), 200);
        assertEquals("PROCESSING", supplemented.get("status").asString());
        assertEquals(4, supplemented.get("statusVersion").asInt());
        assertEquals(2, supplemented.at("/evidence").size());
        assertEquals(3, supplemented.at("/handles").size());
        assertFalse(supplemented.at("/evidence/1/handleId").isNull());
        assertEquals(supplemented.at("/handles/2/id").asLong(),
                supplemented.at("/evidence/1/handleId").asLong());

        // D07：2000 字以内理由必须成功，超过 2000 字明确返回 400，不返回 503。
        String reason1001 = "申".repeat(1001);
        var longReason = call(a, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, "TASK_COMPLETION", reason1001, "reason-1001"), 200);
        assertEquals(1001, longReason.get("reason").asString().codePointCount(0,
                longReason.get("reason").asString().length()));
        rawCall(a, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, "EVIDENCE_QUALITY", "超".repeat(2001), "reason-2001"), 400);

        // 窗口关闭后：已有争议仍返回原工单，新争议返回规则与联系指引，不新增工单。
        jdbc.update("UPDATE result_publication SET published_at='2026-10-01 00:00:00' WHERE result_id=?", resultId);
        var existingAfterWindow = call(a, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, null, "窗口关闭后回查", "appeal-after-window"), 200);
        assertEquals(appealId, existingAfterWindow.get("id").asLong());
        var expired = rawCall(a, "POST", "/projects/" + c.pid() + "/appeals",
                appealBody(resultId, "EVIDENCE_QUALITY", "超期新争议", "appeal-expired"), 409);
        assertEquals("APPEAL_WINDOW_CLOSED", expired.get("code").asString());
        assertEquals(7, expired.at("/data/appealPolicy/appealWindowDays").asInt());
        assertNotNull(expired.at("/data/contactEntry/entry"));

        var detail = call(a, "GET", "/projects/" + c.pid() + "/appeals/" + appealId, null, 200);
        assertEquals("PROCESSING", detail.get("status").asString());
        assertEquals(2, detail.at("/evidence").size());
    }

    @Test
    void replayDecisionWithPre020Receipt() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var c = fixture(teacher, a, actor("STUDENT"));
        seedFacts(c, teacher);
        long v1 = publishV1(c, teacher);
        long id = createAppeal(a, c, v1, null, "legacy-create").get("id").asLong();
        acceptAppeal(teacher, c, id, "legacy-accept");
        String path = "/projects/" + c.pid() + "/appeals/" + id + "/decision";
        String key = "legacy-" + UUID.randomUUID();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("decision", "ACCEPT");
        body.put("reason", "调整任务完成分");
        body.put("expectedStatusVersion", 2);
        body.put("expectedBaseResultId", v1);
        body.put("requestKey", key);
        body.put("adjustments", List.of(Map.of("indicatorCode", "TASK_COMPLETION",
                "newScore", 100, "reason", "补充了完成记录")));
        var first = call(teacher, "POST", path, body, 200);
        String base = "DECISION|" + id + "|ACCEPT|2|" + v1
                + "|调整任务完成分|TASK_COMPLETION:100:补充了完成记录;|[]|false|null";
        String where = " WHERE project_id=? AND operator_id=? AND operation='APPEAL_DECISION' AND request_key=?";
        String current = org.example.teampulse.application.evaluation.Hash.sha256(base + "|");
        String legacy = org.example.teampulse.application.evaluation.Hash.sha256(base);
        assertEquals(1, jdbc.update("UPDATE evaluation_write_request SET payload_hash=?" + where
                + " AND payload_hash=?", legacy, c.pid(), teacher.id(), key, current));
        var replay = call(teacher, "POST", path, body, 200);
        assertEquals(first.at("/latestAppealRevision/resultId").asLong(),
                replay.at("/latestAppealRevision/resultId").asLong());
        body.put("rebaseDecisions", List.of(Map.of("appealId", id, "decision", "INHERIT")));
        assertEquals("REQUEST_KEY_CONFLICT", rawCall(teacher, "POST", path, body, 409).get("code").asString());
        body.remove("rebaseDecisions");
        body.put("reason", "另一个裁决理由");
        assertEquals("REQUEST_KEY_CONFLICT", rawCall(teacher, "POST", path, body, 409).get("code").asString());
        assertEquals(legacy, jdbc.queryForObject("SELECT payload_hash FROM evaluation_write_request" + where,
                String.class, c.pid(), teacher.id(), key));
    }

    @Test
    void rebaseRequiresExplicitInheritRevokeOverrideAndLinksHandles() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long v1 = publishV1(c, teacher);

        var first = createAppeal(a, c, v1, "EVIDENCE_QUALITY", "rebase-first");
        long firstId = first.get("id").asLong();
        acceptAppeal(teacher, c, firstId, "rebase-first-accept");
        var d1 = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + firstId + "/decision",
                Map.of("decision", "ACCEPT", "reason", "首次调整成果质量", "expectedStatusVersion", 2,
                        "expectedBaseResultId", v1, "requestKey", "rebase-d1-" + UUID.randomUUID(),
                        "adjustments", List.of(Map.of("indicatorCode", "EVIDENCE_QUALITY", "newScore", 90,
                                "reason", "补充成果质量分"))), 200);
        long v2 = d1.at("/latestAppealRevision/resultId").asLong();
        publishResult(c, teacher, v2, "pub-rebase-v2-" + UUID.randomUUID());

        var second = createAppeal(a, c, v2, "TASK_DIFFICULTY", "rebase-second");
        long secondId = second.get("id").asLong();
        acceptAppeal(teacher, c, secondId, "rebase-second-accept");
        Map<String, Object> decision = new LinkedHashMap<>();
        decision.put("decision", "ACCEPT");
        decision.put("reason", "字".repeat(1001)); // D07：裁决理由同样必须支持 2000 字内
        decision.put("expectedStatusVersion", 2);
        decision.put("expectedBaseResultId", v2);
        decision.put("requestKey", "rebase-missing-" + UUID.randomUUID());
        decision.put("adjustments", List.of(Map.of("indicatorCode", "TASK_DIFFICULTY", "newScore", 70,
                "reason", "调整难度")));
        decision.put("rebase", true);
        decision.put("dataCutoff", "2026-10-22 18:00:00");
        var missing = rawCall(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + secondId + "/decision",
                decision, 422);
        assertEquals("REBASE_CONFIRMATIONS_REQUIRED", missing.get("code").asString());
        // 同一指标已声明继承，却同时提交本次覆盖调整，必须明确冲突。
        Map<String, Object> conflict = new LinkedHashMap<>(decision);
        conflict.put("requestKey", "rebase-conflict-" + UUID.randomUUID());
        conflict.put("reason", "同指标冲突");
        conflict.put("adjustments", List.of(
                Map.of("indicatorCode", "EVIDENCE_QUALITY", "newScore", 95),
                Map.of("indicatorCode", "TASK_DIFFICULTY", "newScore", 70)));
        conflict.put("rebaseDecisions", List.of(Map.of("appealId", firstId, "decision", "INHERIT")));
        var conflictResponse = rawCall(teacher, "POST",
                "/projects/" + c.pid() + "/appeals/" + secondId + "/decision", conflict, 422);
        assertEquals("APPEAL_RESOLUTION_CONFLICT", conflictResponse.get("code").asString());

        decision.put("requestKey", "rebase-inherit-" + UUID.randomUUID());
        decision.put("rebaseDecisions", List.of(Map.of("appealId", firstId, "decision", "INHERIT")));
        var d2 = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + secondId + "/decision", decision, 200);
        long v3 = d2.at("/latestAppealRevision/resultId").asLong();
        assertEquals(0, score(v3, "EVIDENCE_QUALITY").compareTo(new java.math.BigDecimal("90")));
        assertEquals(0, score(v3, "TASK_DIFFICULTY").compareTo(new java.math.BigDecimal("70")));
        var detail = call(teacher, "GET", "/projects/" + c.pid() + "/appeals/" + secondId, null, 200);
        assertTrue(detail.get("priorResolutions").size() >= 2);
        assertFalse(detail.at("/priorResolutions/0/handleId").isNull());
        String delta = jdbc.queryForObject("SELECT delta_json FROM result_revision WHERE new_result_id=?",
                String.class, v3);
        assertTrue(delta.contains("\"handleId\""));
        assertTrue(delta.contains("\"confirmedByHandleId\""));
        assertTrue(delta.contains("\"rebaseDecisions\""));
        publishResult(c, teacher, v3, "pub-rebase-v3-" + UUID.randomUUID());

        var third = createAppeal(a, c, v3, "VALID_RECORD", "rebase-third");
        long thirdId = third.get("id").asLong();
        acceptAppeal(teacher, c, thirdId, "rebase-third-accept");
        Map<String, Object> revoke = new LinkedHashMap<>();
        revoke.put("decision", "ACCEPT");
        revoke.put("reason", "撤销旧成果质量修正，继承难度修正");
        revoke.put("expectedStatusVersion", 2);
        revoke.put("expectedBaseResultId", v3);
        revoke.put("requestKey", "rebase-revoke-" + UUID.randomUUID());
        revoke.put("adjustments", List.of(Map.of("indicatorCode", "VALID_RECORD", "newScore", 80,
                "reason", "调整有效记录")));
        revoke.put("rebase", true);
        revoke.put("dataCutoff", "2026-10-22 18:00:00");
        revoke.put("rebaseDecisions", List.of(
                Map.of("appealId", firstId, "decision", "REVOKE"),
                Map.of("appealId", secondId, "decision", "INHERIT")));
        var d3 = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + thirdId + "/decision", revoke, 200);
        long v4 = d3.at("/latestAppealRevision/resultId").asLong();
        assertEquals(0, score(v4, "EVIDENCE_QUALITY").compareTo(new java.math.BigDecimal("80")));
        assertEquals(0, score(v4, "TASK_DIFFICULTY").compareTo(new java.math.BigDecimal("70")));
        assertEquals(0, score(v4, "VALID_RECORD").compareTo(new java.math.BigDecimal("80")));
    }

    @Test
    void expiredNeedsInfoCanBeRejectedByTeacher() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long resultId = publishV1(c, teacher);
        var appeal = createAppeal(a, c, resultId, null, "expiry-appeal");
        long appealId = appeal.get("id").asLong();
        acceptAppeal(teacher, c, appealId, "expiry-accept");
        call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/request-info",
                Map.of("comment", "请补证", "requiredMaterials", "原始记录",
                        "dueAt", LocalDateTime.now().plusDays(1).format(FMT),
                        "expectedStatusVersion", 2, "requestKey", "expiry-info"), 200);
        // 模拟补证期限已过：状态仍为 NEEDS_INFO，教师可按理由驳回。
        jdbc.update("UPDATE appeal SET supplement_due_at='2026-10-01 00:00:00' WHERE id=?", appealId);
        var detail = call(teacher, "GET", "/projects/" + c.pid() + "/appeals/" + appealId, null, 200);
        assertEquals("NEEDS_INFO", detail.get("status").asString());
        assertTrue(detail.get("canDecide").asBoolean());
        var rejected = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/decision",
                Map.of("decision", "REJECT", "reason", "补证期限已过，材料不足",
                        "expectedStatusVersion", 3, "requestKey", "expiry-reject"), 200);
        assertEquals("REJECTED", rejected.get("status").asString());
        var handle = rejected.get("handles").get(rejected.get("handles").size() - 1);
        assertEquals("NEEDS_INFO", handle.get("fromStatus").asString());
        assertEquals("REJECTED", handle.get("toStatus").asString());
    }

    @Test
    void concurrentCreateConvergesToOneAppeal() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long resultId = publishV1(c, teacher);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Callable<JsonNode> one = () -> call(a, "POST", "/projects/" + c.pid() + "/appeals",
                    appealBody(resultId, "TASK_COMPLETION", "并发申请", "concurrent-1"), 200);
            Callable<JsonNode> two = () -> call(a, "POST", "/projects/" + c.pid() + "/appeals",
                    appealBody(resultId, "TASK_COMPLETION", "并发申请", "concurrent-2"), 200);
            Future<JsonNode> f1 = pool.submit(one);
            Future<JsonNode> f2 = pool.submit(two);
            long id1 = f1.get(30, TimeUnit.SECONDS).get("id").asLong();
            long id2 = f2.get(30, TimeUnit.SECONDS).get("id").asLong();
            assertEquals(id1, id2);
            Integer count = jdbc.queryForObject("""
                    SELECT COUNT(*) FROM appeal WHERE project_id=? AND dispute_key='INDICATOR:TASK_COMPLETION'
                    """, Integer.class, c.pid());
            assertEquals(1, count);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void acceptRevisionPublishConflictOverrideAndReject() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long resultId = publishV1(c, teacher);

        var appeal = createAppeal(a, c, resultId, null, "decision-appeal-1");
        long appealId = appeal.get("id").asLong();
        acceptAppeal(teacher, c, appealId, "decision-accept-1");
        var decision = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/decision",
                Map.of("decision", "ACCEPT", "reason", "调整任务完成分", "expectedStatusVersion", 2,
                        "expectedBaseResultId", resultId, "requestKey", "decide-1",
                        "adjustments", List.of(Map.of("indicatorCode", "TASK_COMPLETION", "newScore", 100,
                                "reason", "补充了完成记录"))), 200);
        assertEquals("ACCEPTED", decision.get("status").asString());
        long v2 = decision.at("/latestAppealRevision/resultId").asLong();
        assertEquals("DRAFT", decision.at("/latestAppealRevision/status").asString());
        assertTrue(v2 > 0);
        // 发布前本人仍看原发布版；教师能看新工作基线。
        var stillV1 = call(a, "GET", "/projects/" + c.pid() + "/contributions/me?cycleId=" + c.cycleId(), null, 200);
        assertEquals(resultId, stillV1.get("resultId").asLong());
        var current = call(teacher, "GET", "/projects/" + c.pid() + "/contributions/review?cycleId="
                + c.cycleId() + "&memberId=" + c.m1(), null, 200);
        assertEquals(v2, current.at("/currentWork/resultId").asLong());
        var studentDetail = call(a, "GET", "/projects/" + c.pid() + "/appeals/" + appealId, null, 200);
        assertTrue(studentDetail.get("currentWork").isNull());
        assertTrue(studentDetail.at("/latestAppealRevision/displayScore").isNull());

        // 独立发布新版本后本人视图更新，旧版保留。
        call(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId=" + c.cycleId()
                + "&resultId=" + v2 + "&memberId=" + c.m1() + "&requestKey=pub-v2-" + UUID.randomUUID(), null, 200);
        var nowV2 = call(a, "GET", "/projects/" + c.pid() + "/contributions/me?cycleId=" + c.cycleId(), null, 200);
        assertEquals(v2, nowV2.get("resultId").asLong());
        var publishedDetail = call(a, "GET", "/projects/" + c.pid() + "/appeals/" + appealId, null, 200);
        assertEquals(v2, publishedDetail.get("publishedAppealResultId").asLong());
        assertEquals("PUBLISHED", publishedDetail.at("/latestAppealRevision/status").asString());

        // 同指标再次申诉：未显式取代旧结论，裁决必须返回冲突。
        var second = createAppeal(a, c, v2, "TASK_COMPLETION", "decision-appeal-2");
        long secondId = second.get("id").asLong();
        acceptAppeal(teacher, c, secondId, "decision-accept-2");
        var conflict = rawCall(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + secondId + "/decision",
                Map.of("decision", "ACCEPT", "reason", "再次调整", "expectedStatusVersion", 2,
                        "expectedBaseResultId", v2, "requestKey", "decide-conflict",
                        "adjustments", List.of(Map.of("indicatorCode", "TASK_COMPLETION", "newScore", 80))), 422);
        assertEquals("APPEAL_RESOLUTION_CONFLICT", conflict.get("code").asString());

        var resolved = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + secondId + "/decision",
                Map.of("decision", "ACCEPT", "reason", "显式取代旧结论", "expectedStatusVersion", 2,
                        "expectedBaseResultId", v2, "requestKey", "decide-override",
                        "adjustments", List.of(Map.of("indicatorCode", "TASK_COMPLETION", "newScore", 80)),
                        "overrideAppealIds", List.of(appealId)), 200);
        assertEquals("ACCEPTED", resolved.get("status").asString());
        long v3 = resolved.at("/latestAppealRevision/resultId").asLong();
        assertTrue(v3 > v2);
        call(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId=" + c.cycleId()
                + "&resultId=" + v3 + "&memberId=" + c.m1() + "&requestKey=pub-v3-" + UUID.randomUUID(), null, 200);
        // 被显式取代的旧结论只保留原发布版；仍 ACTIVE 的第二张工单指向新发布版。
        assertEquals(v2, call(a, "GET", "/projects/" + c.pid() + "/appeals/" + appealId, null, 200)
                .get("publishedAppealResultId").asLong());
        assertEquals(v3, call(a, "GET", "/projects/" + c.pid() + "/appeals/" + secondId, null, 200)
                .get("publishedAppealResultId").asLong());

        // 驳回不生成新版本，保留理由。
        var third = createAppeal(a, c, v2, "EVIDENCE_QUALITY", "decision-appeal-3");
        long thirdId = third.get("id").asLong();
        acceptAppeal(teacher, c, thirdId, "decision-accept-3");
        Integer before = jdbc.queryForObject("SELECT COUNT(*) FROM contribution_result WHERE member_id=?",
                Integer.class, c.m1());
        var rejected = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + thirdId + "/decision",
                Map.of("decision", "REJECT", "reason", "证据不足，维持原结果", "expectedStatusVersion", 2,
                        "requestKey", "decide-reject"), 200);
        assertEquals("REJECTED", rejected.get("status").asString());
        assertTrue(rejected.get("latestAppealRevisionId").isNull());
        assertEquals(before, jdbc.queryForObject("SELECT COUNT(*) FROM contribution_result WHERE member_id=?",
                Integer.class, c.m1()));
        var handles = call(a, "GET", "/projects/" + c.pid() + "/appeals/" + thirdId, null, 200).get("handles");
        assertEquals("证据不足，维持原结果", handles.get(handles.size() - 1).get("comment").asString());
    }
}
