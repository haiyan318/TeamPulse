package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.Executors;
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
class DependencyScheduleRiskTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}

    String baseUrl() {
        return "http://127.0.0.1:" + env.getRequiredProperty("local.server.port") + "/api";
    }

    JsonNode rawCall(Actor actor, String method, String path, Object body, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .header("Content-Type", "application/json");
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
        String name = "r_" + UUID.randomUUID().toString().substring(0, 12);
        String pwd = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", pwd, "confirmPassword", pwd), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", pwd), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    long createTask(Actor actor, long pid, long teamId, long ownerId, String name,
                    String start, String due, Integer plannedDays, double estHours) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        body.put("description", "测试任务-" + name);
        body.put("startDate", start);
        body.put("dueDate", due);
        body.put("priority", 2);
        body.put("difficulty", 3);
        body.put("estHours", estHours);
        body.put("plannedDays", plannedDays);
        body.put("ownerId", ownerId);
        body.put("requestKey", UUID.randomUUID().toString());
        return call(actor, "POST", "/projects/" + pid + "/teams/" + teamId + "/tasks", body, 200).get("id").asLong();
    }

    @Test
    void dependencyBoundariesCyclesTransitiveWarningsConcurrencyAndCrossTeam() throws Exception {
        var teacher = actor("TEACHER");
        var leader1 = actor("STUDENT");
        var leader2 = actor("STUDENT");
        var outsider = actor("STUDENT");

        long cid = call(teacher, "POST", "/courses", Map.of("name", "软件工程", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "依赖测试项目", "goal", "验证R08", "startDate", "2026-10-01",
                        "endDate", "2026-12-30", "milestones", List.of(), "version", 0), 200).get("id").asLong();
        long otherPid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "另一项目", "goal", "跨项目隔离", "startDate", "2026-10-01",
                        "endDate", "2026-12-30", "milestones", List.of(), "version", 0), 200).get("id").asLong();

        var t1 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(leader1.username)), 200);
        long team1 = t1.get("id").asLong();
        long m1 = t1.at("/members/0/id").asLong();
        call(teacher, "PUT", "/projects/" + pid + "/teams/" + team1 + "/leader", Map.of("memberId", m1, "version", 1), 200);

        var t2 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "二组", "usernames", List.of(leader2.username)), 200);
        long team2 = t2.get("id").asLong();
        long m2 = t2.at("/members/0/id").asLong();
        call(teacher, "PUT", "/projects/" + pid + "/teams/" + team2 + "/leader", Map.of("memberId", m2, "version", 1), 200);

        var otherTeam = call(teacher, "POST", "/projects/" + otherPid + "/teams",
                Map.of("name", "外组", "usernames", List.of(outsider.username)), 200);
        long otherTask = createTask(teacher, otherPid, otherTeam.get("id").asLong(),
                otherTeam.at("/members/0/id").asLong(), "外项目任务", "2026-10-05", "2026-10-09", 3, 2.0);

        long a = createTask(leader1, pid, team1, m1, "任务A", "2026-10-05", "2026-10-06", 2, 2.0);
        long b = createTask(leader1, pid, team1, m1, "任务B", "2026-10-07", "2026-10-09", 3, 3.0);
        long c = createTask(leader1, pid, team1, m1, "任务C", "2026-10-12", "2026-10-14", 2, 2.0);
        long x = createTask(leader1, pid, team1, m1, "并发X", "2026-10-05", "2026-10-06", 2, 2.0);
        long y = createTask(leader1, pid, team1, m1, "并发Y", "2026-10-07", "2026-10-08", 2, 2.0);
        long g2Task = createTask(leader2, pid, team2, m2, "二组任务", "2026-10-05", "2026-10-06", 2, 2.0);

        String depUrl = "/projects/" + pid + "/dependencies";

        // 1. 空批次：不写库不升版
        var empty = call(leader1, "PUT", depUrl + "/batch",
                Map.of("expectedDepVersion", 0, "addEdges", List.of(), "removeEdges", List.of()), 200);
        assertFalse(empty.get("changed").asBoolean());
        assertEquals(0, empty.get("depVersion").asLong());

        // 2. 同边同时增删 -> 422 DEP_CONFLICTING_BATCH_OP
        var conflictOp = rawCall(leader1, "PUT", depUrl + "/batch",
                Map.of("expectedDepVersion", 0,
                        "addEdges", List.of(Map.of("preTaskId", a, "taskId", b)),
                        "removeEdges", List.of(Map.of("preTaskId", a, "taskId", b))), 422);
        assertEquals("DEP_CONFLICTING_BATCH_OP", conflictOp.get("code").asString());

        // 3. 自依赖 -> 422 DEP_SELF_LOOP
        var selfLoop = rawCall(leader1, "POST", depUrl,
                Map.of("preTaskId", a, "taskId", a, "expectedDepVersion", 0), 422);
        assertEquals("DEP_SELF_LOOP", selfLoop.get("code").asString());

        // 4. 越权/跨项目/跨组默认拒绝 403
        call(leader2, "POST", depUrl, Map.of("preTaskId", a, "taskId", b, "expectedDepVersion", 0), 403);
        call(leader1, "POST", depUrl, Map.of("preTaskId", otherTask, "taskId", b, "expectedDepVersion", 0), 403);
        call(leader1, "POST", depUrl, Map.of("preTaskId", g2Task, "taskId", b, "expectedDepVersion", 0), 403);

        // 5. 正常新增 A->B，depVersion 0 -> 1
        var addAB = call(leader1, "POST", depUrl, Map.of("preTaskId", a, "taskId", b, "expectedDepVersion", 0), 200);
        assertTrue(addAB.get("changed").asBoolean());
        assertEquals(1, addAB.get("depVersion").asLong());

        // 6. 重复添加 A->B：净变更为空，不升版；但若混入自依赖则先报 422
        var dup = call(leader1, "POST", depUrl, Map.of("preTaskId", a, "taskId", b, "expectedDepVersion", 1), 200);
        assertFalse(dup.get("changed").asBoolean());
        assertEquals(1, dup.get("depVersion").asLong());
        assertEquals(1, dup.get("skippedDuplicates").size());

        rawCall(leader1, "PUT", depUrl + "/batch",
                Map.of("expectedDepVersion", 1,
                        "addEdges", List.of(Map.of("preTaskId", a, "taskId", b), Map.of("preTaskId", b, "taskId", b)),
                        "removeEdges", List.of()), 422);

        // 删除不存在边 -> ignoredNotFound，不升版
        var notFound = call(leader1, "DELETE", depUrl, Map.of("preTaskId", a, "taskId", c, "expectedDepVersion", 1), 200);
        assertFalse(notFound.get("changed").asBoolean());
        assertEquals(1, notFound.get("depVersion").asLong());
        assertEquals(1, notFound.get("ignoredNotFound").size());

        // 7. 新增 B->C（depVersion=2），再加 C->A 成环 -> 422 整批回滚并返回环路径
        call(leader1, "POST", depUrl, Map.of("preTaskId", b, "taskId", c, "expectedDepVersion", 1), 200);
        var cycle = rawCall(leader1, "PUT", depUrl + "/batch",
                Map.of("expectedDepVersion", 2,
                        "addEdges", List.of(Map.of("preTaskId", a, "taskId", b), Map.of("preTaskId", c, "taskId", a)),
                        "removeEdges", List.of()), 422);
        assertEquals("DEP_CYCLE_DETECTED", cycle.get("code").asString());
        assertEquals(4, cycle.at("/data/cyclePath").size());
        assertEquals(2, call(leader1, "GET", depUrl, null, 200).get("depVersion").asLong());

        // 8. 传递冗余边 A->C：允许保存并给出 warnings
        var transitive = call(leader1, "POST", depUrl, Map.of("preTaskId", a, "taskId", c, "expectedDepVersion", 2), 200);
        assertEquals(3, transitive.get("depVersion").asLong());
        assertFalse(transitive.get("warnings").isEmpty());

        // 9. 并发加互为反向边 X->Y 与 Y->X（同一 expectedDepVersion=3）：最多一个成功，另一个 409
        try (var pool = Executors.newFixedThreadPool(2)) {
            var f1 = pool.submit(() -> {
                var req = HttpRequest.newBuilder(URI.create(baseUrl() + depUrl))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + leader1.token)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                mapper.writeValueAsString(Map.of("preTaskId", x, "taskId", y, "expectedDepVersion", 3))));
                return client.send(req.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
            });
            var f2 = pool.submit(() -> {
                var req = HttpRequest.newBuilder(URI.create(baseUrl() + depUrl))
                        .header("Content-Type", "application/json")
                        .header("Authorization", "Bearer " + leader1.token)
                        .POST(HttpRequest.BodyPublishers.ofString(
                                mapper.writeValueAsString(Map.of("preTaskId", y, "taskId", x, "expectedDepVersion", 3))));
                return client.send(req.build(), HttpResponse.BodyHandlers.ofString()).statusCode();
            });
            List<Integer> codes = List.of(f1.get(), f2.get());
            assertTrue(codes.contains(200) && codes.contains(409), "Expected one 200 and one 409, got " + codes);
        }
        // 用最新 depVersion=4 重试反向边应被成环拒绝
        var edgesNow = call(leader1, "GET", depUrl, null, 200);
        assertEquals(4, edgesNow.get("depVersion").asLong());
        boolean hasXY = false;
        for (var e : edgesNow.get("edges")) {
            if (e.get("preTaskId").asLong() == x && e.get("taskId").asLong() == y) hasXY = true;
        }
        rawCall(leader1, "POST", depUrl,
                Map.of("preTaskId", hasXY ? y : x, "taskId", hasXY ? x : y, "expectedDepVersion", 4), 422);

        // 10. 教师开启跨组只读引用开关后，教师可跨组建立依赖（二组任务作为一组前置）
        call(teacher, "PUT", depUrl + "/policy", Map.of("allowCrossTeamRef", true), 200);
        var cross = call(teacher, "POST", depUrl, Map.of("preTaskId", g2Task, "taskId", a, "expectedDepVersion", 4), 200);
        assertEquals(5, cross.get("depVersion").asLong());

        // 若库中存在异常残留循环依赖边，关键路径查询应返回 422 DEP_CYCLE_DETECTED 而非 500
        jdbc.update("INSERT INTO task_dependency(project_id, pre_task_id, task_id, created_by, created_at) VALUES (?,?,?,?,?)",
                pid, a, g2Task, teacher.id, LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        try {
            var cycleCp = rawCall(teacher, "GET", "/projects/" + pid + "/schedule/critical-path?forceRefresh=true", null, 422);
            assertEquals("DEP_CYCLE_DETECTED", cycleCp.get("code").asString());
        } finally {
            jdbc.update("DELETE FROM task_dependency WHERE project_id=? AND pre_task_id=? AND task_id=?",
                    pid, a, g2Task);
        }
    }

    @Test
    void commitSurvivesAnalysisRefreshFailureAndReturnsPendingRefresh() throws Exception {
        var teacher = actor("TEACHER");
        var student = actor("STUDENT");
        long cid = call(teacher, "POST", "/courses", Map.of("name", "软工2", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "刷新降级测试", "goal", "走查8", "startDate", "2026-10-01",
                        "endDate", "2026-12-30", "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var team = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "甲组", "usernames", List.of(student.username)), 200);
        long teamId = team.get("id").asLong();
        long mId = team.at("/members/0/id").asLong();
        long t1 = createTask(teacher, pid, teamId, mId, "T1", "2026-10-05", "2026-10-06", 2, 2.0);
        long t2 = createTask(teacher, pid, teamId, mId, "T2", "2026-10-07", "2026-10-09", 3, 3.0);

        // 先产生一份 VALID 快照
        var initialCp = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        long oldSnapId = initialCp.get("snapshotId").asLong();
        assertEquals("VALID", initialCp.get("snapshotStatus").asString());

        // 模拟提交后关键路径快照写入失败（仅限定当前项目，避免影响 H2 内存库中其他用例的历史行）
        jdbc.execute("ALTER TABLE critical_path_snapshot ADD CONSTRAINT fail_snap_test CHECK (project_id <> " + pid + " OR dep_version < 1)");
        try {
            var res = call(teacher, "POST", "/projects/" + pid + "/dependencies",
                    Map.of("preTaskId", t1, "taskId", t2, "expectedDepVersion", 0), 200);
            assertTrue(res.get("saved").asBoolean());
            assertTrue(res.get("changed").asBoolean());
            assertEquals(1, res.get("depVersion").asLong());
            assertEquals("PENDING_REFRESH", res.get("analysisStatus").asString());
            // 依赖已持久化未回滚，旧快照已置 EXPIRED
            assertEquals(1, call(teacher, "GET", "/projects/" + pid + "/dependencies", null, 200).get("edges").size());
            assertEquals("EXPIRED", call(teacher, "GET",
                    "/projects/" + pid + "/schedule/snapshots/" + oldSnapId, null, 200).get("snapshotStatus").asString());
        } finally {
            jdbc.execute("ALTER TABLE critical_path_snapshot DROP CONSTRAINT fail_snap_test");
        }
        // 故障恢复后查询可重新计算并产出新 VALID 快照
        var recovered = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals("COMPUTED", recovered.get("analysisStatus").asString());
        assertEquals(5, recovered.get("totalDays").asInt());
    }

    @Test
    void criticalPathParallelPathsCancelledBlockingMissingPlanAndHistoricalBaseline() throws Exception {
        var teacher = actor("TEACHER");
        var student = actor("STUDENT");
        long cid = call(teacher, "POST", "/courses", Map.of("name", "软工3", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "关键路径算例", "goal", "走查9-12", "startDate", "2026-10-01",
                        "endDate", "2026-12-30", "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var team = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "计划组", "usernames", List.of(student.username)), 200);
        long teamId = team.get("id").asLong();
        long mId = team.at("/members/0/id").asLong();

        // AT-05 固定算例：A=2, B=3, C=1, D=2；A->B, A->C, B->D, C->D
        long a = createTask(teacher, pid, teamId, mId, "A", "2026-10-05", "2026-10-06", 2, 4.0);
        long b = createTask(teacher, pid, teamId, mId, "B", "2026-10-07", "2026-10-09", 3, 6.0);
        long c = createTask(teacher, pid, teamId, mId, "C", "2026-10-07", "2026-10-07", 1, 2.0);
        long d = createTask(teacher, pid, teamId, mId, "D", "2026-10-12", "2026-10-13", 2, 4.0);

        call(teacher, "PUT", "/projects/" + pid + "/dependencies/batch",
                Map.of("expectedDepVersion", 0, "addEdges", List.of(
                        Map.of("preTaskId", a, "taskId", b),
                        Map.of("preTaskId", a, "taskId", c),
                        Map.of("preTaskId", b, "taskId", d),
                        Map.of("preTaskId", c, "taskId", d)), "removeEdges", List.of()), 200);

        var cp1 = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals("COMPUTED", cp1.get("analysisStatus").asString());
        assertEquals(7, cp1.get("totalDays").asInt());
        assertEquals(1, cp1.get("criticalPaths").size());
        List<Long> firstPath = new ArrayList<>();
        for (var node : cp1.at("/criticalPaths/0")) firstPath.add(node.asLong());
        assertEquals(List.of(a, b, d), firstPath);
        assertEquals(2, cp1.at("/nodeMetrics/" + c + "/tf").asInt());
        long snap1Id = cp1.get("snapshotId").asLong();

        // 复用同一三元组快照
        var cp1Cached = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals(snap1Id, cp1Cached.get("snapshotId").asLong());

        // 记录改期前的时点，供历史基线查询（走查 12）；DATETIME(6) 含微秒，先跨过整秒边界再采样
        Thread.sleep(1050);
        String beforeAdjust = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
                .format(LocalDateTime.now(ZoneId.of("Asia/Shanghai")));
        Thread.sleep(1050);

        // 追加新计划版本把 C 改为 3 工作日 -> 两条并列关键路径 A->B->D 与 A->C->D
        var appended = call(teacher, "POST", "/projects/" + pid + "/schedule/plans",
                Map.of("changeReason", "调整C工期", "items", List.of(
                        Map.of("taskId", c, "plannedStartDate", "2026-10-07", "plannedDueDate", "2026-10-15", "plannedDays", 3))), 200);
        var cp2 = appended.get("analysis");
        assertEquals(7, cp2.get("totalDays").asInt());
        assertEquals(2, cp2.get("criticalPaths").size());
        assertEquals(0, cp2.at("/nodeMetrics/" + c + "/tf").asInt());

        // 验证历史计划基线查询（AD-01 改期仍取原基线、AD-02 首版、AD-03 缺失不回退）
        var resolvedOld = call(teacher, "GET",
                "/projects/" + pid + "/schedule/plans/resolve?taskIds=" + c + "&planQueryAt="
                        + beforeAdjust.replace(" ", "%20") + "&queryMode=LATEST_AT_OR_BEFORE", null, 200);
        assertEquals("FOUND", resolvedOld.at("/0/baselineStatus").asString());
        assertEquals("2026-10-07", resolvedOld.at("/0/plannedDueDate").asString());
        assertEquals(1, resolvedOld.at("/0/plannedDays").asInt());

        var resolvedMissing = call(teacher, "GET",
                "/projects/" + pid + "/schedule/plans/resolve?taskIds=" + c
                        + "&planQueryAt=2020-01-01%2000:00:00&queryMode=LATEST_AT_OR_BEFORE", null, 200);
        assertEquals("MISSING", resolvedMissing.at("/0/baselineStatus").asString());
        assertTrue(resolvedMissing.at("/0/plannedDueDate").isNull());

        // 暂停任务 A：pausedTaskIds 与 pausedOnCritical 独立标记
        String taskAUrl = "/projects/" + pid + "/teams/" + teamId + "/tasks/" + a;
        call(teacher, "POST", taskAUrl + "/status", Map.of("target", "IN_PROGRESS", "rowVersion", 1), 200);
        call(teacher, "POST", taskAUrl + "/status", Map.of("target", "PAUSED", "rowVersion", 2, "reason", "等待材料"), 200);
        var cpPaused = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals(1, cpPaused.get("pausedOnCritical").size());
        assertEquals(a, cpPaused.at("/pausedOnCritical/0").asLong());

        // 取消前置 A：关键路径排除 A，但 blockingItems 保留 PRE_TASK_CANCELLED 阻塞说明，且允许删除已取消前置边
        call(teacher, "POST", taskAUrl + "/status", Map.of("target", "CANCELLED", "rowVersion", 3, "reason", "需求砍掉"), 200);
        var cpCancelled = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals(5, cpCancelled.get("totalDays").asInt()); // B(3)+D(2) or C(3)+D(2)
        boolean foundCancelledBlock = false;
        for (var bi : cpCancelled.get("blockingItems")) {
            if (bi.get("taskId").asLong() == b && "PRE_TASK_CANCELLED".equals(bi.get("reasonType").asString())) {
                foundCancelledBlock = true;
            }
        }
        assertTrue(foundCancelledBlock, "B must report PRE_TASK_CANCELLED blocking after A is cancelled");
        // 删除指向已取消前置 A 的边合法
        call(teacher, "PUT", "/projects/" + pid + "/dependencies/batch",
                Map.of("expectedDepVersion", 1, "addEdges", List.of(), "removeEdges", List.of(
                        Map.of("preTaskId", a, "taskId", b), Map.of("preTaskId", a, "taskId", c))), 200);

        // 缺工期校验（周末闭区间 0 工作日且无 plannedDays，即便 estHours=12.0 也不得替代）
        long weekendTask = createTask(teacher, pid, teamId, mId, "纯周末任务", "2026-10-03", "2026-10-04", null, 12.0);
        var cpMissing = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals("MISSING_PLAN", cpMissing.get("analysisStatus").asString());
        assertTrue(cpMissing.get("totalDays").isNull());
        assertEquals(weekendTask, cpMissing.at("/missingPlanTaskIds/0").asLong());
    }

    @Test
    void riskEngineFiveTypesDedupHistoryHandlingRulesAndCrossTeamIsolation() throws Exception {
        var teacher = actor("TEACHER");
        var leader1 = actor("STUDENT");
        var member1 = actor("STUDENT");
        var student2 = actor("STUDENT");

        long cid = call(teacher, "POST", "/courses", Map.of("name", "风险课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "风险预警项目", "goal", "验证R10", "startDate", "2026-01-01",
                        "endDate", "2027-12-31", "milestones", List.of(), "version", 0), 200).get("id").asLong();

        var t1 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(leader1.username, member1.username)), 200);
        long team1 = t1.get("id").asLong();
        long lm1 = t1.at("/members/0/id").asLong();
        call(teacher, "PUT", "/projects/" + pid + "/teams/" + team1 + "/leader", Map.of("memberId", lm1, "version", 1), 200);

        var t2 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "二组", "usernames", List.of(student2.username)), 200);
        long team2 = t2.get("id").asLong();

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        // 1) 逾期活动任务（负责给 leader1）
        long overdueTask = createTask(leader1, pid, team1, lm1, "逾期任务",
                today.minusDays(15).toString(), today.minusDays(4).toString(), 5, 5.0);
        // 2) 临期任务（负责给 leader1）
        long upcomingTask = createTask(leader1, pid, team1, lm1, "临期任务",
                today.minusDays(2).toString(), today.plusDays(1).toString(), 3, 4.0);
        // 3) 阻塞 + 长期无有效更新任务（负责给 leader1，由此 3 项非取消任务全集中在 leader1 -> 触发 IMBALANCE）
        long staleTask = createTask(leader1, pid, team1, lm1, "停滞任务",
                today.minusDays(12).toString(), today.plusDays(10).toString(), 5, 6.0);
        // 4) 已取消的过期任务 -> 不得触发活动任务逾期
        long cancelledOverdue = createTask(leader1, pid, team1, lm1, "已取消过期任务",
                today.minusDays(20).toString(), today.minusDays(10).toString(), 3, 2.0);
        call(leader1, "POST", "/projects/" + pid + "/teams/" + team1 + "/tasks/" + cancelledOverdue + "/status",
                Map.of("target", "CANCELLED", "rowVersion", 1, "reason", "取消"), 200);

        // 让 staleTask 进入 IN_PROGRESS 并回拨其状态时间到 10 天前；再写入一条被核对为 INVALID 的工作记录，验证无效记录不算有效更新
        call(leader1, "POST", "/projects/" + pid + "/teams/" + team1 + "/tasks/" + staleTask + "/status",
                Map.of("target", "IN_PROGRESS", "rowVersion", 1), 200);
        jdbc.update("UPDATE task_status_history SET changed_at=? WHERE task_id=? AND to_status='IN_PROGRESS'",
                LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusDays(10), staleTask);
        long badLogId = call(leader1, "POST", "/projects/" + pid + "/teams/" + team1 + "/tasks/" + staleTask + "/worklogs",
                Map.of("content", "水一条无效记录", "hoursSpent", 0.5, "requestKey", "wl-bad-1"), 200).get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/teams/" + team1 + "/tasks/" + staleTask + "/worklogs/" + badLogId + "/verify",
                Map.of("status", "INVALID", "note", "无实质进展", "expectedVersion", 1), 200);

        // 添加依赖 overdueTask -> upcomingTask 触发 DEP_BLOCKED
        call(leader1, "POST", "/projects/" + pid + "/dependencies",
                Map.of("preTaskId", overdueTask, "taskId", upcomingTask, "expectedDepVersion", 0), 200);

        // 扫描风险
        var scan1 = call(teacher, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        Set<String> types = new HashSet<>();
        long overdueRiskId = 0;
        long imbalanceRiskId = 0;
        for (var ev : scan1.get("events")) {
            types.add(ev.get("riskType").asString());
            if ("OVERDUE".equals(ev.get("riskType").asString())) {
                // 确认不包含已取消任务
                assertNotEquals(cancelledOverdue, ev.get("primaryTaskId").asLong());
                overdueRiskId = ev.get("id").asLong();
            }
            if ("IMBALANCE".equals(ev.get("riskType").asString())) {
                assertEquals(3, ev.get("affectedTaskIds").size());
                imbalanceRiskId = ev.get("id").asLong();
            }
        }
        assertEquals(Set.of("OVERDUE", "UPCOMING", "DEP_BLOCKED", "STALE_UPDATE", "IMBALANCE"), types);

        // 跨组隔离（关闭跨组授权时）：二组学生不能查询一组风险/详情，且计划版本、关键路径、快照与风险 dataHints 均不得泄露一组任务或名称
        call(student2, "GET", "/projects/" + pid + "/risks?teamId=" + team1, null, 403);
        call(student2, "GET", "/projects/" + pid + "/risks/" + overdueRiskId, null, 403);
        var student2Risks = call(student2, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        assertEquals(0, student2Risks.get("events").size());
        String s2Hints = student2Risks.get("dataHints").toString();
        assertFalse(s2Hints.contains("T" + staleTask), "Must not leak team1 task in dataHints: " + s2Hints);
        assertFalse(s2Hints.contains("一组"), "Must not leak team1 name in dataHints: " + s2Hints);
        assertTrue(s2Hints.contains("二组") || s2Hints.contains("暂无有效任务"), "Should only show team2 hints: " + s2Hints);

        var student2Cp = call(student2, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals(0, student2Cp.get("topoOrder").size());
        assertEquals(0, student2Cp.get("blockingItems").size());
        assertEquals(0, call(student2, "GET", "/projects/" + pid + "/schedule/plans", null, 200).size());
        var teacherCp = call(teacher, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        long teacherSnapId = teacherCp.get("snapshotId").asLong();
        var student2Snap = call(student2, "GET", "/projects/" + pid + "/schedule/snapshots/" + teacherSnapId, null, 200);
        assertEquals(0, student2Snap.get("topoOrder").size());
        assertEquals(0, student2Snap.get("blockingItems").size());
        assertTrue(student2Snap.get("criticalPaths").isEmpty());

        // 同证据去重：连续扫描三次，OVERDUE 与 IMBALANCE（含小数对比）均不新增重复事件、evidenceHistory 保持 1 条
        var scan2 = call(teacher, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        var scan3 = call(teacher, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        assertEquals(scan1.get("events").size(), scan2.get("events").size());
        assertEquals(scan1.get("events").size(), scan3.get("events").size());
        var detail1 = call(leader1, "GET", "/projects/" + pid + "/risks/" + overdueRiskId, null, 200);
        assertEquals(1, detail1.get("evidenceHistory").size());
        var imbalanceDetail = call(leader1, "GET", "/projects/" + pid + "/risks/" + imbalanceRiskId, null, 200);
        assertEquals(1, imbalanceDetail.get("evidenceHistory").size());

        // 若曾开启跨组依赖（team1 overdueTask -> team2 t2Task）后又关闭跨组授权，student2 的 DEP_BLOCKED 不泄露一组前置任务与用户名
        long t2m = t2.at("/members/0/id").asLong();
        long t2Task = createTask(teacher, pid, team2, t2m, "二组独立任务",
                today.plusDays(1).toString(), today.plusDays(10).toString(), 2, 2.0);
        call(teacher, "PUT", "/projects/" + pid + "/dependencies/policy", Map.of("allowCrossTeamRef", true), 200);
        call(teacher, "POST", "/projects/" + pid + "/dependencies",
                Map.of("preTaskId", overdueTask, "taskId", t2Task, "expectedDepVersion", 1), 200);
        // 开启跨组授权时，student2 在关键路径可看到项目阻塞列表（含二组 t2Task 被一组 overdueTask 阻塞）
        var student2CpCross = call(student2, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals(2, student2CpCross.get("blockingItems").size());
        assertTrue(student2CpCross.get("blockingItems").toString().contains(String.valueOf(t2Task)));
        // 关闭跨组授权后，student2 在关键路径及 DEP_BLOCKED 风险证据中不得看到一组 taskId 或负责人名
        call(teacher, "PUT", "/projects/" + pid + "/dependencies/policy", Map.of("allowCrossTeamRef", false), 200);
        var student2CpClosed = call(student2, "GET", "/projects/" + pid + "/schedule/critical-path", null, 200);
        assertEquals(1, student2CpClosed.get("topoOrder").size());
        assertEquals(t2Task, student2CpClosed.at("/topoOrder/0").asLong());
        assertFalse(student2CpClosed.get("nodeMetrics").has(String.valueOf(overdueTask)));
        assertTrue(student2CpClosed.get("blockingItems").isEmpty());
        var student2ScanAfterClose = call(student2, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        boolean checkedDepBlocked = false;
        long crossBlockedRiskId = 0;
        for (var ev : student2ScanAfterClose.get("events")) {
            if ("DEP_BLOCKED".equals(ev.get("riskType").asString())) {
                checkedDepBlocked = true;
                crossBlockedRiskId = ev.get("id").asLong();
                assertFalse(ev.at("/evidence/blockingPreTaskIds").toString().contains(String.valueOf(overdueTask)),
                        "Must redact team1 preTaskId: " + ev.get("evidence"));
                assertFalse(ev.at("/evidence/preTaskOwners").toString().contains(leader1.username),
                        "Must redact team1 ownerName: " + ev.get("evidence"));
            }
        }
        assertTrue(checkedDepBlocked, "Team2 task blocked by external pre-task should still alert DEP_BLOCKED safely");
        var crossBlockedDetail = call(student2, "GET", "/projects/" + pid + "/risks/" + crossBlockedRiskId, null, 200);
        assertFalse(crossBlockedDetail.toString().contains(leader1.username), "Detail & history must redact team1 ownerName");
        call(teacher, "DELETE", "/projects/" + pid + "/dependencies",
                Map.of("preTaskId", overdueTask, "taskId", t2Task, "expectedDepVersion", 2), 200);

        // 证据变化保留历史：修改逾期任务截止日期使逾期天数改变，重新扫描 -> evidenceHistory 增至 2 条
        call(teacher, "POST", "/projects/" + pid + "/schedule/plans",
                Map.of("changeReason", "核对截止日", "items", List.of(
                        Map.of("taskId", overdueTask, "plannedStartDate", today.minusDays(15).toString(),
                                "plannedDueDate", today.minusDays(9).toString(), "plannedDays", 5))), 200);
        call(teacher, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        var detail2 = call(leader1, "GET", "/projects/" + pid + "/risks/" + overdueRiskId, null, 200);
        assertEquals("HIGH", detail2.at("/event/level").asString());
        assertEquals(2, detail2.get("evidenceHistory").size());

        // 处置记录留痕：普通成员无权处置（403），组长或教师可处置
        call(member1, "POST", "/projects/" + pid + "/risks/" + overdueRiskId + "/handle",
                Map.of("targetStatus", "HANDLING", "actionNote", "越权处置"), 403);
        var handled = call(leader1, "POST", "/projects/" + pid + "/risks/" + overdueRiskId + "/handle",
                Map.of("targetStatus", "HANDLING", "actionNote", "已安排加紧赶工并拆分接口"), 200);
        assertEquals("HANDLING", handled.at("/event/status").asString());
        assertEquals(1, handled.get("handlingHistory").size());

        // 教师更新风险规则产生新版本 V1
        var rule = call(teacher, "PUT", "/projects/" + pid + "/risks/rules",
                Map.of("upcomingDays", 5, "staleDays", 3, "imbalanceRatio", 0.55, "minTasksForImbalance", 3), 200);
        assertEquals(1, rule.get("versionNo").asLong());
        assertEquals(1, call(teacher, "GET", "/projects/" + pid + "/risks/rules", null, 200).size());

        // 关闭项目后禁止写入处置和更新规则
        call(teacher, "POST", "/projects/" + pid + "/close", Map.of("version", 1), 200);
        call(teacher, "POST", "/projects/" + pid + "/risks/" + overdueRiskId + "/handle",
                Map.of("targetStatus", "RESOLVED", "actionNote", "关闭后尝试处置"), 409);
        call(teacher, "PUT", "/projects/" + pid + "/risks/rules",
                Map.of("upcomingDays", 2, "staleDays", 2, "imbalanceRatio", 0.50, "minTasksForImbalance", 2), 409);
    }

    @Test
    void studentRiskScanCannotCreateOrResolveOtherTeamRisks() throws Exception {
        var teacher = actor("TEACHER");
        var studentA = actor("STUDENT");
        var studentB = actor("STUDENT");

        long cid = call(teacher, "POST", "/courses", Map.of("name", "跨组风险隔离课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "跨组风险写隔离", "goal", "验证R10学生写范围", "startDate", "2026-01-01",
                        "endDate", "2027-12-31", "milestones", List.of(), "version", 0), 200).get("id").asLong();

        var teamARes = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "甲组", "usernames", List.of(studentA.username)), 200);
        long teamA = teamARes.get("id").asLong();
        long memberA = teamARes.at("/members/0/id").asLong();

        var teamBRes = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "乙组", "usernames", List.of(studentB.username)), 200);
        long teamB = teamBRes.get("id").asLong();
        long memberB = teamBRes.at("/members/0/id").asLong();

        LocalDate today = LocalDate.now(ZoneId.of("Asia/Shanghai"));
        createTask(teacher, pid, teamA, memberA, "甲组逾期任务",
                today.minusDays(10).toString(), today.minusDays(2).toString(), 3, 4.0);
        long taskB = createTask(teacher, pid, teamB, memberB, "乙组逾期任务",
                today.minusDays(10).toString(), today.minusDays(2).toString(), 3, 4.0);

        // 1) 甲组学生打开风险总览（refresh=true）：仅生成甲组风险，数据库不得生成乙组任何风险事件
        var scanA = call(studentA, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        assertEquals(1, scanA.get("events").size());
        assertEquals(teamA, scanA.at("/events/0/teamId").asLong());
        assertEquals(1, jdbc.queryForObject(
                "SELECT COUNT(*) FROM risk_event WHERE project_id=? AND team_id=?", Integer.class, pid, teamA));
        assertEquals(0, jdbc.queryForObject(
                "SELECT COUNT(*) FROM risk_event WHERE project_id=? AND team_id=?", Integer.class, pid, teamB));

        // 2) 乙组学生扫描后，数据库生成乙组的 OPEN 逾期风险事件
        var scanB = call(studentB, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        assertEquals(1, scanB.get("events").size());
        assertEquals("OPEN", jdbc.queryForObject(
                "SELECT status FROM risk_event WHERE project_id=? AND team_id=? AND risk_type='OVERDUE'",
                String.class, pid, teamB));

        // 3) 教师取消乙组逾期任务后，甲组学生点击重新扫描：乙组风险事件必须保持 OPEN，不得被甲组操作改为 RESOLVED
        call(teacher, "POST", "/projects/" + pid + "/teams/" + teamB + "/tasks/" + taskB + "/status",
                Map.of("target", "CANCELLED", "rowVersion", 1, "reason", "任务取消"), 200);
        call(studentA, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        assertEquals("OPEN", jdbc.queryForObject(
                "SELECT status FROM risk_event WHERE project_id=? AND team_id=? AND risk_type='OVERDUE'",
                String.class, pid, teamB));

        // 4) 乙组学生（或教师）自己扫描后，乙组该风险事件才正常转为 RESOLVED
        var scanBAfter = call(studentB, "GET", "/projects/" + pid + "/risks?refresh=true", null, 200);
        assertEquals("RESOLVED", scanBAfter.at("/events/0/status").asString());
        assertEquals("RESOLVED", jdbc.queryForObject(
                "SELECT status FROM risk_event WHERE project_id=? AND team_id=? AND risk_type='OVERDUE'",
                String.class, pid, teamB));
    }
}
