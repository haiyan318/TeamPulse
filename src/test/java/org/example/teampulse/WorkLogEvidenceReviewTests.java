package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class WorkLogEvidenceReviewTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}

    String baseUrl() {
        return "http://127.0.0.1:" + env.getRequiredProperty("local.server.port") + "/api";
    }

    JsonNode call(Actor actor, String method, String path, Object body, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .header("Content-Type", "application/json");
        if (actor != null) req.header("Authorization", "Bearer " + actor.token);
        req.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, res.statusCode(), method + " " + path + " -> " + res.body());
        var json = mapper.readTree(res.body());
        assertTrue(json.has("code") && json.has("message") && json.has("timestamp"));
        return json.get("data");
    }

    JsonNode uploadFile(Actor actor, String path, String title, String summary, String reqKey,
                        String fileName, String contentType, byte[] content, int expected) throws Exception {
        String boundary = "----TeamPulseTestBoundary" + UUID.randomUUID();
        var out = new java.io.ByteArrayOutputStream();
        writeField(out, boundary, "title", title);
        writeField(out, boundary, "summary", summary);
        writeField(out, boundary, "requestKey", reqKey);
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(content);
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        var req = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .header("Authorization", "Bearer " + actor.token)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(out.toByteArray()));
        var res = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, res.statusCode(), "UPLOAD " + path + " -> " + res.body());
        return mapper.readTree(res.body()).get("data");
    }

    private void writeField(java.io.ByteArrayOutputStream out, String boundary, String name, String val) throws Exception {
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(val.getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }

    Actor actor(String role) throws Exception {
        String name = "u_" + UUID.randomUUID().toString().substring(0, 12);
        String pwd = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", pwd, "confirmPassword", pwd), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", pwd), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    record Setup(Actor teacher, Actor leader, Actor member, Actor outsider,
                 long projectId, long teamId, long leaderMemberId, long memberId, long taskId) {}

    Setup setupTask() throws Exception {
        var teacher = actor("TEACHER");
        var leader = actor("STUDENT");
        var member = actor("STUDENT");
        var outsider = actor("STUDENT");
        long cid = call(teacher, "POST", "/courses", Map.of("name", "软工", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "协作系统", "goal", "验收R06-R07", "startDate", "2026-10-01",
                        "endDate", "2026-12-30", "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var team = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "开发组", "usernames", List.of(leader.username, member.username)), 200);
        long teamId = team.get("id").asLong();
        long lmId = team.at("/members/0/id").asLong();
        long mId = team.at("/members/1/id").asLong();
        call(teacher, "PUT", "/projects/" + pid + "/teams/" + teamId + "/leader",
                Map.of("memberId", lmId, "version", 1), 200);
        // 另一组仅含 outsider
        call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "外部组", "usernames", List.of(outsider.username)), 200);
        long tid = call(leader, "POST", "/projects/" + pid + "/teams/" + teamId + "/tasks",
                Map.of("name", "核心接口开发", "description", "实现并自测", "startDate", "2026-10-05",
                        "dueDate", "2026-10-12", "priority", 3, "difficulty", 3, "estHours", 4.0,
                        "ownerId", mId, "requestKey", UUID.randomUUID().toString()), 200).get("id").asLong();
        return new Setup(teacher, leader, member, outsider, pid, teamId, lmId, mId, tid);
    }

    @Test
    void workLogValidationRevisionVerificationAndProjectReadOnly() throws Exception {
        var s = setupTask();
        String base = "/projects/" + s.projectId + "/teams/" + s.teamId + "/tasks/" + s.taskId + "/worklogs";

        // 拒绝空内容、负投入、缺失请求号、越权读写
        call(s.outsider, "GET", base, null, 403);
        call(s.outsider, "POST", base, Map.of("content", "越权", "hoursSpent", 1.0, "requestKey", "wl-out"), 403);
        call(s.member, "POST", base, Map.of("content", "  ", "hoursSpent", 1.0, "requestKey", "wl-blank"), 400);
        call(s.member, "POST", base, Map.of("content", "正常内容", "hoursSpent", -0.5, "requestKey", "wl-neg"), 400);
        call(s.member, "POST", base, Map.of("content", "缺请求号", "hoursSpent", 1.0), 400);

        // 正常创建、修订并保留旧版历史
        String reqKey1 = "wl-" + UUID.randomUUID();
        Map<String, Object> firstCreatePayload = Map.of(
                "content", "完成接口初稿", "hoursSpent", 2.5, "problems", "待联调", "nextPlan", "补测试",
                "requestKey", reqKey1);
        var created = call(s.member, "POST", base, firstCreatePayload, 200);
        long logId = created.get("id").asLong();
        assertEquals(1, created.get("currentVersion").asLong());
        assertEquals("PENDING", created.get("verifyStatus").asString());

        // 1) 连续重复提交（同 requestKey + 同内容）幂等返回原记录，不生成两条记录
        var dupLog = call(s.member, "POST", base, firstCreatePayload, 200);
        assertEquals(logId, dupLog.get("id").asLong());
        assertEquals(1, call(s.member, "GET", base, null, 200).size());

        // 同 requestKey 用于不同内容返回 409 冲突
        call(s.member, "POST", base,
                Map.of("content", "篡改后的内容", "hoursSpent", 2.5, "problems", "待联调", "nextPlan", "补测试",
                        "requestKey", reqKey1), 409);

        // 2) 并发重复提交（同 requestKey + 同内容）仅生成 1 条记录
        String concurrentKey = "wl-conc-" + UUID.randomUUID();
        Map<String, Object> concurrentPayload = Map.of(
                "content", "Fix API bug", "hoursSpent", 1.0, "problems", "", "nextPlan", "",
                "requestKey", concurrentKey);
        long secondLogId;
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> call(s.member, "POST", base, concurrentPayload, 200));
            var right = pool.submit(() -> call(s.member, "POST", base, concurrentPayload, 200));
            var l = left.get();
            var r = right.get();
            assertEquals(l.get("id").asLong(), r.get("id").asLong());
            secondLogId = l.get("id").asLong();
        }
        assertNotEquals(logId, secondLogId);
        assertEquals(2, call(s.member, "GET", base, null, 200).size());

        // 3) 模拟连续两天填写完全相同内容（不同 requestKey），各投入 2.5 小时 -> 共 2 条记录、累计 5.0 小时
        String day1Key = "wl-day1-" + UUID.randomUUID();
        String day2Key = "wl-day2-" + UUID.randomUUID();
        var day1Log = call(s.member, "POST", base,
                Map.of("content", "日常联调与问题排查", "hoursSpent", 2.5, "problems", "无", "nextPlan", "继续跟进",
                        "requestKey", day1Key), 200);
        var day2Log = call(s.member, "POST", base,
                Map.of("content", "日常联调与问题排查", "hoursSpent", 2.5, "problems", "无", "nextPlan", "继续跟进",
                        "requestKey", day2Key), 200);
        assertNotEquals(day1Log.get("id").asLong(), day2Log.get("id").asLong());
        assertEquals(4, call(s.member, "GET", base, null, 200).size());
        java.math.BigDecimal sameContentHours = jdbc.queryForObject(
                "SELECT SUM(hours_spent) FROM work_log WHERE task_id=? AND content=?",
                java.math.BigDecimal.class, s.taskId, "日常联调与问题排查");
        assertEquals(0, new java.math.BigDecimal("5.0").compareTo(sameContentHours));

        // 非作者禁止修订
        call(s.leader, "PUT", base + "/" + logId,
                Map.of("content", "替改", "hoursSpent", 3.0, "expectedVersion", 1), 403);

        // 组长核对为无效（不填说明被拒）
        call(s.leader, "POST", base + "/" + logId + "/verify",
                Map.of("status", "INVALID", "note", "", "expectedVersion", 1), 400);
        var invalid = call(s.leader, "POST", base + "/" + logId + "/verify",
                Map.of("status", "INVALID", "note", "缺少具体模块说明", "expectedVersion", 1), 200);
        assertEquals("INVALID", invalid.get("verifyStatus").asString());

        // 原作者修订后版本号递增、核对状态复位，且可查旧版与原核对历史
        var revised = call(s.member, "PUT", base + "/" + logId,
                Map.of("content", "补全工作记录接口与测试", "hoursSpent", 3.5, "expectedVersion", 1), 200);
        assertEquals(2, revised.get("currentVersion").asLong());
        assertEquals("PENDING", revised.get("verifyStatus").asString());
        // 过期版本修订冲突
        call(s.member, "PUT", base + "/" + logId,
                Map.of("content", "旧版冲突", "hoursSpent", 1.0, "expectedVersion", 1), 409);

        // 4) 修订原记录后重放原创建请求 -> 幂等返回原记录（当前版本 v2），不重复建档
        var replayed = call(s.member, "POST", base, firstCreatePayload, 200);
        assertEquals(logId, replayed.get("id").asLong());
        assertEquals(2, replayed.get("currentVersion").asLong());
        assertEquals(4, call(s.member, "GET", base, null, 200).size());

        // 教师核对 v2 为有效
        call(s.teacher, "POST", base + "/" + logId + "/verify",
                Map.of("status", "VERIFIED", "note", "核对属实", "expectedVersion", 2), 200);
        var hist = call(s.member, "GET", base + "/" + logId + "/history", null, 200);
        assertEquals(2, hist.get("revisions").size());
        assertEquals("完成接口初稿", hist.at("/revisions/1/content").asString());
        assertEquals(2, hist.get("verifications").size());
        assertEquals("VERIFIED", hist.at("/verifications/0/status").asString());
        assertEquals("INVALID", hist.at("/verifications/1/status").asString());

        // 关闭项目后禁止写入但允许查阅
        call(s.teacher, "POST", "/projects/" + s.projectId + "/close", Map.of("version", 1), 200);
        call(s.member, "POST", base, Map.of("content", "关闭后", "hoursSpent", 1.0, "requestKey", "wl-closed"), 409);
        assertEquals(4, call(s.member, "GET", base, null, 200).size());
    }

    @Test
    void evidenceUploadAuthorizationIdempotencyAndFailureRollback() throws Exception {
        var s = setupTask();
        String base = "/projects/" + s.projectId + "/teams/" + s.teamId + "/tasks/" + s.taskId + "/evidences";

        // 非法链接、空文件、危险后缀、越权拒绝
        call(s.member, "POST", base + "/link",
                Map.of("title", "演示", "summary", "说明", "linkUrl", "javascript:alert(1)", "requestKey", "k1"), 400);
        uploadFile(s.member, base + "/file", "空文件", "说明", "k2", "empty.txt", "text/plain", new byte[0], 400);
        uploadFile(s.member, base + "/file", "脚本", "说明", "k3", "run.exe", "application/octet-stream", "x".getBytes(), 400);
        uploadFile(s.outsider, base + "/file", "越权", "说明", "k4", "doc.txt", "text/plain", "ok".getBytes(), 403);

        // 文件上传与幂等重试
        byte[] payload = "TeamPulse R06 成果内容".getBytes(StandardCharsets.UTF_8);
        String key = "upload-" + UUID.randomUUID();
        var v1 = uploadFile(s.member, base + "/file", "设计文档", "首版上传", key, "design.md", "text/markdown", payload, 200);
        var retry = uploadFile(s.member, base + "/file", "设计文档", "首版上传", key, "design.md", "text/markdown", payload, 200);
        assertEquals(v1.get("id").asLong(), retry.get("id").asLong());
        assertEquals(1, v1.get("versionNo").asLong());
        assertEquals("DRAFT", v1.get("status").asString());
        // 同键不同内容冲突
        uploadFile(s.member, base + "/file", "篡改标题", "首版上传", key, "design.md", "text/markdown", payload, 409);

        // 授权下载校验：本组成员可下，他组成员 403
        long evId = v1.get("id").asLong();
        var dlReq = HttpRequest.newBuilder(URI.create(baseUrl() + base + "/" + evId + "/download"))
                .header("Authorization", "Bearer " + s.leader.token).GET().build();
        var dlRes = client.send(dlReq, HttpResponse.BodyHandlers.ofByteArray());
        assertEquals(200, dlRes.statusCode());
        assertArrayEquals(payload, dlRes.body());

        var forbiddenDl = HttpRequest.newBuilder(URI.create(baseUrl() + base + "/" + evId + "/download"))
                .header("Authorization", "Bearer " + s.outsider.token).GET().build();
        assertEquals(403, client.send(forbiddenDl, HttpResponse.BodyHandlers.ofString()).statusCode());

        // 模拟落库失败：不生成成果版本，且已写盘文件被清理
        Path taskDir = Path.of(env.getRequiredProperty("teampulse.storage.path"),
                "p" + s.projectId, "t" + s.taskId);
        long beforeFiles = Files.list(taskDir).count();
        jdbc.execute("ALTER TABLE evidence ADD CONSTRAINT fail_ev_test CHECK (task_id <> " + s.taskId + " OR version_no < 2)");
        try {
            uploadFile(s.member, base + "/file", "失败版本", "应当回滚", "fail-key",
                    "fail.pdf", "application/pdf", "pdf-bytes".getBytes(), 503);
            assertEquals(1, call(s.member, "GET", base, null, 200).size());
            assertEquals(beforeFiles, Files.list(taskDir).count());
        } finally {
            jdbc.execute("ALTER TABLE evidence DROP CONSTRAINT fail_ev_test");
        }
    }

    @Test
    void reviewSubmitNoSelfReviewRejectResubmitReopenAndAtomicRollback() throws Exception {
        var s = setupTask();
        String taskBase = "/projects/" + s.projectId + "/teams/" + s.teamId + "/tasks/" + s.taskId;
        String evBase = taskBase + "/evidences";
        String revBase = taskBase + "/reviews";

        // 开始任务（NOT_STARTED -> IN_PROGRESS，rowVersion=2）
        call(s.member, "POST", taskBase + "/status", Map.of("target", "IN_PROGRESS", "rowVersion", 1), 200);

        // 普通状态入口继续拒绝直接转 REVIEWING 或 DONE
        call(s.member, "POST", taskBase + "/status", Map.of("target", "REVIEWING", "rowVersion", 2), 409);
        call(s.leader, "POST", taskBase + "/status", Map.of("target", "DONE", "rowVersion", 2), 409);

        // 组长自己上传并提交成果 v1 -> 组长试图自审被 403 拒绝！
        long v1Id = call(s.leader, "POST", evBase + "/link",
                Map.of("title", "代码仓库 v1", "summary", "首版实现", "linkUrl", "https://example.com/pr/1",
                        "requestKey", "ev-v1"), 200).get("id").asLong();
        var submitted = call(s.leader, "POST", revBase + "/submit",
                Map.of("evidenceId", v1Id, "taskRowVersion", 2, "note", "请审阅"), 200);
        assertEquals("REVIEWING", submitted.at("/detail/task/status").asString());
        assertEquals(3, submitted.at("/detail/task/rowVersion").asLong());

        // 禁止未授权自审（包括提交人==上传人，以及组长代成员提交后的自审）
        call(s.leader, "POST", revBase + "/decision",
                Map.of("evidenceId", v1Id, "taskRowVersion", 3, "approved", true, "comment", "自审", "qualityScore", 5), 403);

        // 教师退回必须填理由
        call(s.teacher, "POST", revBase + "/decision",
                Map.of("evidenceId", v1Id, "taskRowVersion", 3, "approved", false, "comment", "  "), 400);
        // 教师退回成功：原版 v1 保留且状态为 REJECTED，任务退回 IN_PROGRESS
        var rejected = call(s.teacher, "POST", revBase + "/decision",
                Map.of("evidenceId", v1Id, "taskRowVersion", 3, "approved", false, "comment", "缺少异常处理"), 200);
        assertEquals("IN_PROGRESS", rejected.at("/detail/task/status").asString());
        assertEquals(4, rejected.at("/detail/task/rowVersion").asLong());
        assertEquals("REJECTED", rejected.at("/evidences/0/status").asString());

        // 已退回的旧版 v1 不能再次提交
        call(s.member, "POST", revBase + "/submit",
                Map.of("evidenceId", v1Id, "taskRowVersion", 4, "note", "重提旧版"), 409);

        // 成员上传新版 v2 并提交（IN_PROGRESS -> REVIEWING，rowVersion=5）
        long v2Id = call(s.member, "POST", evBase + "/link",
                Map.of("title", "代码仓库 v2", "summary", "补齐异常处理", "linkUrl", "https://example.com/pr/2",
                        "requestKey", "ev-v2"), 200).get("id").asLong();
        call(s.member, "POST", revBase + "/submit",
                Map.of("evidenceId", v2Id, "taskRowVersion", 4, "note", "已修复"), 200);

        // 用过期成果版本 v1 审核被 409 拒绝
        call(s.leader, "POST", revBase + "/decision",
                Map.of("evidenceId", v1Id, "taskRowVersion", 5, "approved", true, "comment", "错审旧版"), 409);

        // 模拟审核记录写入失败 -> 状态、成果与审核一并回滚
        jdbc.execute("ALTER TABLE review_record ADD CONSTRAINT fail_rev_test CHECK (task_id <> " + s.taskId + " OR action <> 'APPROVE')");
        try {
            call(s.leader, "POST", revBase + "/decision",
                    Map.of("evidenceId", v2Id, "taskRowVersion", 5, "approved", true, "comment", "通过", "qualityScore", 4), 503);
            assertEquals("REVIEWING", call(s.leader, "GET", taskBase, null, 200).at("/task/status").asString());
            assertEquals("SUBMITTED", call(s.leader, "GET", evBase, null, 200).at("/0/status").asString());
        } finally {
            jdbc.execute("ALTER TABLE review_record DROP CONSTRAINT fail_rev_test");
        }

        // 组长审核成员提交的 v2 通过（非自审），任务转 DONE（rowVersion=6）
        var approved = call(s.leader, "POST", revBase + "/decision",
                Map.of("evidenceId", v2Id, "taskRowVersion", 5, "approved", true, "comment", "质量良好", "qualityScore", 5), 200);
        assertEquals("DONE", approved.at("/detail/task/status").asString());
        assertEquals(6, approved.at("/detail/task/rowVersion").asLong());
        assertEquals("APPROVED", approved.at("/evidences/0/status").asString());

        // 教师发起复核（DONE -> REVIEWING，rowVersion=7），组长无权发起复核
        call(s.leader, "POST", revBase + "/reopen", Map.of("taskRowVersion", 6, "reason", "越权复核"), 403);
        var reopened = call(s.teacher, "POST", revBase + "/reopen",
                Map.of("taskRowVersion", 6, "reason", "抽查边界条件"), 200);
        assertEquals("REVIEWING", reopened.at("/detail/task/status").asString());
        assertEquals(7, reopened.at("/detail/task/rowVersion").asLong());

        // 教师复核再次通过 -> DONE
        var finalDone = call(s.teacher, "POST", revBase + "/decision",
                Map.of("evidenceId", v2Id, "taskRowVersion", 7, "approved", true, "comment", "复核通过", "qualityScore", 4), 200);
        assertEquals("DONE", finalDone.at("/detail/task/status").asString());
        assertEquals(6, finalDone.get("reviews").size());

        // 成员上传成果 v3，由组长提交审核后，组长不得自行审核通过或退回（403），需由教师审核
        call(s.teacher, "POST", revBase + "/reopen",
                Map.of("taskRowVersion", 8, "reason", "退回重提测试"), 200);
        call(s.teacher, "POST", revBase + "/decision",
                Map.of("evidenceId", v2Id, "taskRowVersion", 9, "approved", false, "comment", "请重传v3"), 200);
        long v3Id = call(s.member, "POST", evBase + "/link",
                Map.of("title", "代码仓库 v3", "summary", "成员上传", "linkUrl", "https://example.com/pr/3",
                        "requestKey", "ev-v3"), 200).get("id").asLong();
        call(s.leader, "POST", revBase + "/submit",
                Map.of("evidenceId", v3Id, "taskRowVersion", 10, "note", "组长代为提交"), 200);
        call(s.leader, "POST", revBase + "/decision",
                Map.of("evidenceId", v3Id, "taskRowVersion", 11, "approved", true, "comment", "自审通过"), 403);
        call(s.leader, "POST", revBase + "/decision",
                Map.of("evidenceId", v3Id, "taskRowVersion", 11, "approved", false, "comment", "自审退回"), 403);
        var teacherApproved = call(s.teacher, "POST", revBase + "/decision",
                Map.of("evidenceId", v3Id, "taskRowVersion", 11, "approved", true, "comment", "教师审核通过", "qualityScore", 5), 200);
        assertEquals("DONE", teacherApproved.at("/detail/task/status").asString());
    }
}
