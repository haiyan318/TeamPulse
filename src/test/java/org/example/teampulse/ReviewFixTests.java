package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 审查回归测试：
 * - D01 存在有效计划版本时，冻结评分输入与生成成绩不得返回 500（version_no 为 BIGINT，原先 (Integer) 强转抛 CCE）。
 * - D23 发布必须校验结果归属成员，切换成员后不得发布上一名成员的成绩。
 */
@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class ReviewFixTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    record Actor(String token, String username, long id) {}
    record Project(long pid, long team, long m1, long m2, long cycleId) {}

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
        String name = "rf_" + UUID.randomUUID().toString().substring(0, 10);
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

    Project fixture(Actor teacher, Actor a, Actor b, String cycleStart, String cycleEnd) throws Exception {
        long cid = call(teacher, "POST", "/courses", Map.of("name", "回归课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "回归项目", "goal", "D01/D23", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(a.username, b.username)), 200);
        long team = t.get("id").asLong();
        long m1 = t.at("/members/0/id").asLong();
        long m2 = t.at("/members/1/id").asLong();
        var cyc = call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles",
                Map.of("name", "10月互评", "startAt", cycleStart, "endAt", cycleEnd,
                        "teamIds", List.of(team),
                        "indicators", List.of("协作配合", "沟通响应", "成果质量", "责任承担"),
                        "scaleMin", 1, "scaleMax", 5, "minValidReviews", 1, "visibility", "TEACHER"), 200);
        long cycleId = cyc.get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles/" + cycleId + "/open", null, 200);
        return new Project(pid, team, m1, m2, cycleId);
    }

    long activeRule(Actor teacher, Project p, String cutoff) throws Exception {
        var rule = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules",
                Map.of("name", "回归规则", "cycleId", p.cycleId(), "algorithmVersion", "P4_V1",
                        "dataCutoff", cutoff, "weights", weights(), "paramsJson", "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\",\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}"), 200);
        long ruleId = rule.get("id").asLong();
        call(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules/" + ruleId + "/activate", null, 200);
        return ruleId;
    }

    /** 直接落一条任务及其计划版本与计划项，使「存在有效计划版本」成立。 */
    long seedTaskWithPlanVersion(Actor teacher, Project p, long ownerMemberId, LocalDateTime createdAt) {
        String hash = "0".repeat(64);
        jdbc.update("""
                INSERT INTO task(project_id,team_id,name,description,priority,difficulty,est_hours,
                    start_date,due_date,owner_id,status,created_by,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, p.pid(), p.team(), "回归任务", "用于 D01 回归", 2, 3, new BigDecimal("4.0"),
                Date.valueOf(LocalDate.of(2026, 10, 2)), Date.valueOf(LocalDate.of(2026, 10, 20)),
                ownerMemberId, "NOT_STARTED", teacher.id(),
                "rf-" + UUID.randomUUID(), hash, Timestamp.valueOf(createdAt));
        Long taskId = jdbc.queryForObject("SELECT MAX(id) FROM task WHERE project_id=?", Long.class, p.pid());
        jdbc.update("""
                INSERT INTO schedule_plan_version(project_id,version_no,calendar_mode,effective_at,created_by)
                VALUES (?,?,?,?,?)
                """, p.pid(), 1L, "MON_FRI", Timestamp.valueOf(LocalDateTime.of(2026, 9, 30, 0, 0)), teacher.id());
        Long planVersionId = jdbc.queryForObject(
                "SELECT MAX(id) FROM schedule_plan_version WHERE project_id=?", Long.class, p.pid());
        jdbc.update("""
                INSERT INTO schedule_plan_item(plan_version_id,project_id,task_id,planned_start_date,
                    planned_due_date,est_hours_snapshot)
                VALUES (?,?,?,?,?,?)
                """, planVersionId, p.pid(), taskId,
                Date.valueOf(LocalDate.of(2026, 10, 2)), Date.valueOf(LocalDate.of(2026, 10, 18)),
                new BigDecimal("4.0"));
        return taskId;
    }

    @Test
    void d01PlanVersionMustNotBreakFreezeAndGenerate() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var p = fixture(teacher, a, b, "2026-10-01 00:00:00", "2026-10-22 18:00:00");
        String cutoff = "2026-10-22 18:00:00";
        long ruleId = activeRule(teacher, p, cutoff);
        seedTaskWithPlanVersion(teacher, p, p.m1(), LocalDateTime.of(2026, 10, 2, 9, 0));

        // 冻结评分输入：存在有效计划版本时必须是 200，不得 500
        var snap = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/snapshots",
                Map.of("ruleVersionId", ruleId, "cycleId", p.cycleId(), "memberId", p.m1(), "dataCutoff", cutoff), 200);
        assertTrue(snap.get("id").asLong() > 0);

        // 生成成绩：同样不得 500
        var gen = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/generate",
                Map.of("ruleVersionId", ruleId, "cycleId", p.cycleId(), "memberId", p.m1(),
                        "dataCutoff", cutoff, "requestKey", UUID.randomUUID().toString()), 200);
        assertNotNull(gen.get("result"));
        assertEquals(p.m1(), gen.at("/result/memberId").asLong());
    }

    @Test
    void d23PublishMustRejectResultOfAnotherMember() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var p = fixture(teacher, a, b, "2026-10-01 00:00:00", "2026-10-22 18:00:00");
        String cutoff = "2026-10-22 18:00:00";
        long ruleId = activeRule(teacher, p, cutoff);

        var gen = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/generate",
                Map.of("ruleVersionId", ruleId, "cycleId", p.cycleId(), "memberId", p.m1(),
                        "dataCutoff", cutoff, "requestKey", UUID.randomUUID().toString()), 200);
        long resultId = gen.at("/result/id").asLong();
        assertEquals(p.m1(), gen.at("/result/memberId").asLong());

        // 切换到成员2后仍带成员1的 resultId 发布：必须被拒（400），不得发布上一名成员的成绩
        rawCall(teacher, "POST", "/projects/" + p.pid() + "/contributions/publish?cycleId=" + p.cycleId()
                + "&resultId=" + resultId + "&memberId=" + p.m2()
                + "&requestKey=" + UUID.randomUUID(), null, 400);

        // 成员匹配时按原有规则处理（此处数据不足非 DRAFT，应 409），证明守卫不会误伤正常路径
        rawCall(teacher, "POST", "/projects/" + p.pid() + "/contributions/publish?cycleId=" + p.cycleId()
                + "&resultId=" + resultId + "&memberId=" + p.m1()
                + "&requestKey=" + UUID.randomUUID(), null, 409);
    }
}
