package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.example.teampulse.application.reporting.ReportService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** R18/R19：报告持久化、下载二次鉴权、审计、归档只读与受控恢复。 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class ReportArchiveTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReportService reportService;
    final HttpClient client = HttpClient.newHttpClient();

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

    HttpResponse<byte[]> download(Actor actor, String path, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(baseUrl() + path));
        if (actor != null) req.header("Authorization", "Bearer " + actor.token);
        var res = client.send(req.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(expected, res.statusCode());
        return res;
    }

    Actor actor(String role) throws Exception {
        String name = "rp_" + UUID.randomUUID().toString().substring(0, 10);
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
        long cid = call(teacher, "POST", "/courses", Map.of("name", "报告课", "term", "2026 秋"), 200)
                .get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "报告项目", "goal", "R18", "startDate", "2026-10-01", "endDate", "2026-12-31",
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
                """, c.pid(), c.team(), "任务甲", "报告测试", 2, 3, 4.0,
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
        call(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId=" + c.cycleId()
                + "&resultId=" + resultId + "&memberId=" + c.m1() + "&requestKey=pub-" + UUID.randomUUID(), null, 200);
        return resultId;
    }

    long makeLeader(Ctx c, Actor teacher, long memberId) throws Exception {
        long version = jdbc.queryForObject("SELECT version FROM team WHERE id=?", Long.class, c.team());
        call(teacher, "PUT", "/projects/" + c.pid() + "/teams/" + c.team() + "/leader",
                Map.of("memberId", memberId, "version", version), 200);
        return version + 1;
    }

    Map<String, Object> reportBody(Ctx c, String requestKey) {
        return Map.of("cycleId", c.cycleId(), "teamId", c.team(), "reportType", "FINAL",
                "periodStart", "2026-10-01", "periodEnd", "2026-10-31",
                "title", "阶段报告", "dataRange", "一组", "requestKey", requestKey);
    }

    Map<String, Object> reportBody(Ctx c, String requestKey, String start, String end) {
        Map<String, Object> body = new HashMap<>(reportBody(c, requestKey));
        body.put("reportType", "WEEKLY");
        body.put("periodStart", start);
        body.put("periodEnd", end);
        return body;
    }

    JsonNode awaitReport(Actor actor, Ctx c, String reportId) throws Exception {
        for (int i = 0; i < 100; i++) {
            var view = call(actor, "GET", "/projects/" + c.pid() + "/reports/" + reportId, null, 200);
            String status = view.get("status").asString();
            if ("SUCCEEDED".equals(status) || "FAILED".equals(status)) return view;
            Thread.sleep(100);
        }
        fail("报告异步生成超时");
        return null;
    }

    @Test
    void reportIsPersistentAsyncFrozenAndRevokedAccessDenied() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long v1 = publishV1(c, teacher);
        makeLeader(c, teacher, c.m1());

        // 普通成员即使属于本组也不能生成报告。
        rawCall(b, "POST", "/projects/" + c.pid() + "/reports", reportBody(c, "report-b"), 403);

        var created = call(a, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "report-a-" + UUID.randomUUID()), 200);
        String reportIdA = created.get("reportId").asString();
        assertEquals("PENDING", created.get("status").asString());
        var doneA = awaitReport(a, c, reportIdA);
        assertEquals("SUCCEEDED", doneA.get("status").asString());
        assertTrue(doneA.get("downloadable").asBoolean());
        assertEquals(v1, doneA.at("/fixedReport/reference/results/0/resultId").asLong());

        // 下载必须再次鉴权；拿到 reportId 也不能绕过。
        var file = download(a, "/projects/" + c.pid() + "/reports/" + reportIdA + "/download", 200);
        String html = new String(file.body(), StandardCharsets.UTF_8);
        assertTrue(html.contains("阶段报告"));
        assertTrue(html.contains("固定引用"));

        // 发布 V2 后：A 仍按 V1 重读，B 使用 V2。
        var appeal = call(a, "POST", "/projects/" + c.pid() + "/appeals", Map.of(
                "originalResultId", v1, "disputeType", "OVERALL", "reason", "申诉",
                "materials", List.of(Map.of("kind", "TEXT", "title", "材料", "content", "记录")),
                "requestKey", "ap-" + UUID.randomUUID()), 200);
        long appealId = appeal.get("id").asLong();
        call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/accept",
                Map.of("expectedStatusVersion", 1, "requestKey", "acc-" + UUID.randomUUID()), 200);
        var decision = call(teacher, "POST", "/projects/" + c.pid() + "/appeals/" + appealId + "/decision",
                Map.of("decision", "ACCEPT", "reason", "修正", "expectedStatusVersion", 2,
                        "expectedBaseResultId", v1, "requestKey", "dec-" + UUID.randomUUID(),
                        "adjustments", List.of(Map.of("indicatorCode", "TASK_COMPLETION", "newScore", 100))), 200);
        long v2 = decision.at("/latestAppealRevision/resultId").asLong();
        call(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId=" + c.cycleId()
                + "&resultId=" + v2 + "&memberId=" + c.m1() + "&requestKey=pub-v2-" + UUID.randomUUID(), null, 200);
        var createdB = call(a, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "report-b-" + UUID.randomUUID()), 200);
        String reportIdB = createdB.get("reportId").asString();
        var doneB = awaitReport(a, c, reportIdB);
        assertEquals(v2, doneB.at("/fixedReport/reference/results/0/resultId").asLong());
        var rereadA = call(a, "GET", "/projects/" + c.pid() + "/reports/" + reportIdA, null, 200);
        assertEquals(v1, rereadA.at("/fixedReport/reference/results/0/resultId").asLong());

        // 失败后重试：完成前不冒充成功。
        jdbc.update("UPDATE report_job SET status='FAILED',error_message='模拟失败',completed_at=NULL WHERE report_id=?",
                reportIdA);
        var retried = call(a, "POST", "/projects/" + c.pid() + "/reports/" + reportIdA + "/retry", null, 200);
        assertEquals("PENDING", retried.get("status").asString());
        assertEquals("SUCCEEDED", awaitReport(a, c, reportIdA).get("status").asString());

        // 撤销组长授权后，旧报告不可读也不可下载。
        makeLeader(c, teacher, c.m2());
        rawCall(a, "GET", "/projects/" + c.pid() + "/reports/" + reportIdA, null, 403);
        download(a, "/projects/" + c.pid() + "/reports/" + reportIdA + "/download", 403);

        // D01：启动恢复必须在可写事务中执行，否则中断任务无法标记为失败。
        jdbc.update("UPDATE report_job SET status='GENERATING',error_message='',completed_at=NULL WHERE report_id=?",
                reportIdA);
        reportService.recoverInterrupted();
        assertEquals("FAILED", jdbc.queryForObject("SELECT status FROM report_job WHERE report_id=?",
                String.class, reportIdA));
        assertTrue(jdbc.queryForObject("SELECT error_message FROM report_job WHERE report_id=?",
                String.class, reportIdA).contains("重启"));
    }

    @Test
    void archiveRequiresUnresolvedConfirmationThenReadOnlyRestoreAndAudit() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        long v1 = publishV1(c, teacher);
        makeLeader(c, teacher, c.m1());
        var appeal = call(a, "POST", "/projects/" + c.pid() + "/appeals", Map.of(
                "originalResultId", v1, "disputeType", "OVERALL", "reason", "未结申诉",
                "materials", List.of(Map.of("kind", "TEXT", "title", "材料", "content", "记录")),
                "requestKey", "arch-ap-" + UUID.randomUUID()), 200);

        var blocked = rawCall(teacher, "POST", "/projects/" + c.pid() + "/archive",
                Map.of("reason", "学期结束归档", "confirmUnresolved", false), 409);
        assertEquals("ARCHIVE_UNRESOLVED_APPEALS", blocked.get("code").asString());

        var archived = call(teacher, "POST", "/projects/" + c.pid() + "/archive",
                Map.of("reason", "学期结束归档", "confirmUnresolved", true), 200);
        assertTrue(archived.get("archived").asBoolean());
        assertEquals("CLOSED", jdbc.queryForObject("SELECT status FROM project WHERE id=?", String.class, c.pid()));

        // D04：两个报告创建入口都拒绝归档后的写入，持久化引用数不变；历史读取仍可用。
        long refsBefore = jdbc.queryForObject("SELECT COUNT(*) FROM report_reference", Long.class);
        rawCall(teacher, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "after-archive-" + UUID.randomUUID()), 409);
        rawCall(teacher, "POST", "/projects/" + c.pid() + "/contributions/reports?cycleId=" + c.cycleId()
                + "&teamId=" + c.team(), null, 409);
        assertEquals(refsBefore, jdbc.queryForObject("SELECT COUNT(*) FROM report_reference", Long.class));
        var mine = call(a, "GET", "/projects/" + c.pid() + "/contributions/me?cycleId=" + c.cycleId(), null, 200);
        assertEquals(v1, mine.get("resultId").asLong());
        rawCall(b, "POST", "/projects/" + c.pid() + "/archive/restore",
                Map.of("reason", "普通成员不能解除"), 403);

        var auditPage = call(teacher, "GET", "/projects/" + c.pid() + "/audit?pageNum=1&pageSize=100", null, 200);
        List<String> actions = new ArrayList<>();
        for (JsonNode e : auditPage.get("items")) actions.add(e.get("action").asString());
        assertTrue(actions.contains("APPEAL_CREATED"));
        assertTrue(actions.contains("PROJECT_ARCHIVED"));
        assertTrue(actions.contains("CONTRIBUTION_RESULT_PUBLISHED"));

        var restored = call(teacher, "POST", "/projects/" + c.pid() + "/archive/restore",
                Map.of("reason", "补充材料后恢复"), 200);
        assertFalse(restored.get("archived").asBoolean());
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM project WHERE id=?", String.class, c.pid()));
        var auditAfter = call(teacher, "GET", "/projects/" + c.pid() + "/audit?pageNum=1&pageSize=100", null, 200);
        boolean restoredEvent = false;
        for (JsonNode e : auditAfter.get("items")) {
            if ("PROJECT_RESTORED".equals(e.get("action").asString())) restoredEvent = true;
        }
        assertTrue(restoredEvent);
        // 恢复后可以重新发起被阻塞的普通写入。
        rawCall(teacher, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "after-restore-" + UUID.randomUUID()), 200);
    }

    @Test
    void archiveIntegrityReportsMissingFile() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);
        publishV1(c, teacher);
        makeLeader(c, teacher, c.m1());
        var created = call(a, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "integrity-" + UUID.randomUUID()), 200);
        String reportId = created.get("reportId").asString();
        awaitReport(a, c, reportId);
        String fileKey = jdbc.queryForObject("SELECT file_key FROM report_job WHERE report_id=?",
                String.class, reportId);
        Path file = Path.of(System.getProperty("java.io.tmpdir"), "teampulse-test-files").resolve(fileKey);
        assertTrue(Files.deleteIfExists(file));

        var integrity = call(teacher, "GET", "/projects/" + c.pid() + "/archive/integrity", null, 200);
        assertTrue(integrity.get("missing").toString().contains("REPORT#" + created.get("id").asLong()));
        var blocked = rawCall(teacher, "POST", "/projects/" + c.pid() + "/archive",
                Map.of("reason", "缺文件时必须拒绝"), 409);
        assertEquals("ARCHIVE_INTEGRITY_FAILED", blocked.get("code").asString());
        assertEquals("ACTIVE", jdbc.queryForObject("SELECT status FROM project WHERE id=?", String.class, c.pid()));
    }

    @Test
    void retryLegacyReportUsesFrozenDashboard() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var c = fixture(teacher, a, actor("STUDENT"));
        seedFacts(c, teacher);
        publishV1(c, teacher);
        String path = "/projects/" + c.pid() + "/reports";
        var job = call(teacher, "POST", path, reportBody(c, "legacy-" + UUID.randomUUID()), 200);
        String id = job.get("reportId").asString();
        assertEquals("SUCCEEDED", awaitReport(teacher, c, id).get("status").asString());
        String raw = jdbc.queryForObject("SELECT report_payload_json FROM report_job WHERE report_id=?",
                String.class, id);
        var root = (tools.jackson.databind.node.ObjectNode) mapper.readTree(raw);
        String old = """
            {"counts":{"NOT_STARTED":0,"IN_PROGRESS":0,"REVIEWING":0,
              "DONE":1,"PAUSED":0,"CANCELLED":0},"activeTotal":1,"doneCount":1,
              "cancelledCount":0,"completionRate":100.0,"evaluatedAt":"2026-12-21 12:00:00"}
            """;
        root.set("progress", mapper.readTree(old));
        String frozen = mapper.writeValueAsString(root);
        assertEquals(1, jdbc.update("""
            UPDATE report_job SET status='FAILED', completed_at=NULL,
                progress_json=?, report_payload_json=? WHERE report_id=?
            """, old, frozen, id));
        call(teacher, "POST", path + "/" + id + "/retry", null, 200);
        assertEquals("SUCCEEDED", awaitReport(teacher, c, id).get("status").asString());
        String html = new String(download(teacher, path + "/" + id + "/download", 200).body(),
                StandardCharsets.UTF_8);
        String visible = html.substring(html.indexOf("<h2>进度</h2>"), html.indexOf("<details>"));
        assertTrue(visible.contains("<td>0</td><td>0</td><td>0</td><td>1</td><td>0</td><td>0</td>"));
        assertTrue(visible.contains("完成率 100%"));
        assertTrue(visible.contains("旧版快照未记录期间发生量"));
        assertEquals(frozen, jdbc.queryForObject(
                "SELECT report_payload_json FROM report_job WHERE report_id=?", String.class, id));
    }

    @Test
    void memberLeaveIsWrittenToUnifiedAudit() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        call(teacher, "POST", "/projects/" + c.pid() + "/teams/" + c.team() + "/members/" + c.m2() + "/leave",
                Map.of("version", 1, "assignments", List.of()), 200);
        var page = call(teacher, "GET", "/projects/" + c.pid() + "/audit?action=MEMBER_LEFT&pageNum=1&pageSize=20",
                null, 200);
        assertEquals(1, page.at("/items").size());
        var item = page.at("/items/0");
        assertEquals("MEMBERSHIP", item.get("objectType").asString());
        assertEquals(c.m2(), item.get("objectId").asLong());
        assertFalse(item.get("beforeJson").isNull());
        assertFalse(item.get("afterJson").isNull());
        // 离组后普通成员不能再读取该项目；教师仍能查询审计。
        rawCall(b, "GET", "/projects/" + c.pid() + "/audit", null, 403);
    }

    @Test
    void taskHandoverIsWrittenToUnifiedAudit() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        Map<String, Object> task = new HashMap<>(Map.of("name", "离组交接任务", "description", "D06",
                "startDate", "2026-10-02", "dueDate", "2026-10-10", "priority", 2, "difficulty", 3,
                "estHours", 4.0, "ownerId", c.m2(), "requestKey", UUID.randomUUID().toString()));
        long taskId = call(teacher, "POST", "/projects/" + c.pid() + "/teams/" + c.team() + "/tasks",
                task, 200).get("id").asLong();
        var preview = call(teacher, "GET", "/projects/" + c.pid() + "/teams/" + c.team() + "/members/"
                + c.m2() + "/handover", null, 200);
        assertEquals(1, preview.get("tasks").size());
        call(teacher, "POST", "/projects/" + c.pid() + "/teams/" + c.team() + "/members/" + c.m2() + "/leave",
                Map.of("version", 1, "assignments", List.of(Map.of("taskId", taskId, "taskVersion", 1,
                        "successorMemberId", c.m1()))), 200);
        var page = call(teacher, "GET", "/projects/" + c.pid() + "/audit?action=TASK_HANDOVER&pageNum=1&pageSize=20",
                null, 200);
        assertEquals(1, page.at("/items").size());
        assertEquals("TASK", page.at("/items/0/objectType").asString());
        assertEquals(taskId, page.at("/items/0/objectId").asLong());
        assertFalse(page.at("/items/0/beforeJson").isNull());
        assertFalse(page.at("/items/0/afterJson").isNull());
    }

    @Test
    void weeklyReportUsesPeriodEndStockAndFrozenProgress() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        String rk = "week-task-" + UUID.randomUUID();
        long task = insertReturningId("""
                INSERT INTO task(project_id,team_id,name,description,priority,difficulty,est_hours,
                    start_date,due_date,owner_id,status,created_by,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, c.pid(), c.team(), "跨周任务", "D03", 2, 3, 4.0,
                java.sql.Date.valueOf("2026-12-18"), java.sql.Date.valueOf("2026-12-25"),
                c.m1(), "DONE", teacher.id(), rk, "h" + rk, "2026-12-18 00:00:00");
        jdbc.update("INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)"
                + " VALUES (?,?,true,1,'2026-12-18 00:00:00',?,3)", task, c.m1(), teacher.id());
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'NOT_STARTED','IN_PROGRESS','开始',?,'2026-12-18 09:00:00',1)", task, teacher.id());
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'IN_PROGRESS','DONE','完成',?,'2026-12-21 10:00:00',2)", task, teacher.id());
        long risk = insertReturningId("""
                INSERT INTO risk_event(project_id,team_id,rule_version_id,risk_type,level,fingerprint,status,
                    primary_task_id,affected_tasks_json,trigger_rule,evidence_json,suggestion,detected_at,updated_at,resolved_at)
                VALUES (?,?,NULL,'OVERDUE','HIGH',?,'RESOLVED',?,?,?,?,?,?,?,?)
                """, c.pid(), c.team(), "week-risk-" + UUID.randomUUID(), task, "[" + task + "]", "周报风险规则",
                "{\"tag\":\"current\"}", "建议", "2026-12-18 08:00:00", "2026-12-22 09:00:00", "2026-12-22 09:00:00");
        jdbc.update("""
                INSERT INTO risk_event_history(risk_event_id,level,evidence_json,affected_tasks_json,recorded_at)
                VALUES (?, 'HIGH', ?, ?, '2026-12-18 08:00:00')
                """, risk, "{\"tag\":\"asof-1218\"}", "[" + task + "]");
        jdbc.update("""
                INSERT INTO risk_event_history(risk_event_id,level,evidence_json,affected_tasks_json,recorded_at)
                VALUES (?, 'HIGH', ?, ?, '2026-12-22 09:00:00')
                """, risk, "{\"tag\":\"asof-1222\"}", "[" + task + "]");

        var lastWeek = call(teacher, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "week-last-" + UUID.randomUUID(), "2026-12-14", "2026-12-20"), 200);
        var lastWeekDone = awaitReport(teacher, c, lastWeek.get("reportId").asString());
        assertEquals("SUCCEEDED", lastWeekDone.get("status").asString());
        assertEquals(0, lastWeekDone.at("/content/progress/stock/counts/DONE").asInt());
        assertEquals(1, lastWeekDone.at("/content/progress/stock/counts/IN_PROGRESS").asInt());
        assertEquals(0, new BigDecimal(lastWeekDone.at("/content/progress/stock/completionRate").asString())
                .compareTo(BigDecimal.ZERO));
        assertEquals(1, lastWeekDone.at("/content/progress/activity/createdTasks").asInt());
        assertEquals(1, lastWeekDone.at("/content/progress/activity/statusChangesTotal").asInt());
        assertEquals(1, lastWeekDone.at("/content/risks/events").size());
        assertEquals("OPEN", lastWeekDone.at("/content/risks/events/0/status").asString());
        assertEquals("asof-1218", lastWeekDone.at("/content/risks/events/0/evidence/tag").asString());

        var thisWeek = call(teacher, "POST", "/projects/" + c.pid() + "/reports",
                reportBody(c, "week-this-" + UUID.randomUUID(), "2026-12-21", "2026-12-27"), 200);
        var thisWeekDone = awaitReport(teacher, c, thisWeek.get("reportId").asString());
        assertEquals(1, thisWeekDone.at("/content/progress/stock/counts/DONE").asInt());
        assertEquals(0, thisWeekDone.at("/content/progress/stock/counts/IN_PROGRESS").asInt());
        assertEquals(0, new BigDecimal(thisWeekDone.at("/content/progress/stock/completionRate").asString())
                .compareTo(BigDecimal.valueOf(100)));
        assertEquals(0, thisWeekDone.at("/content/progress/activity/createdTasks").asInt());
        assertEquals(1, thisWeekDone.at("/content/progress/activity/byTargetStatus/DONE").asInt());
        assertEquals(1, thisWeekDone.at("/content/risks/events").size());
        assertEquals("RESOLVED", thisWeekDone.at("/content/risks/events/0/status").asString());
        assertEquals("asof-1222", thisWeekDone.at("/content/risks/events/0/evidence/tag").asString());

        // 旧周报生成后仍按原周期值重读，不回退到当前进度。
        var reread = call(teacher, "GET", "/projects/" + c.pid() + "/reports/"
                + lastWeek.get("reportId").asString(), null, 200);
        assertEquals(0, reread.at("/content/progress/stock/counts/DONE").asInt());
        assertEquals(1, reread.at("/content/progress/stock/counts/IN_PROGRESS").asInt());
    }
}
