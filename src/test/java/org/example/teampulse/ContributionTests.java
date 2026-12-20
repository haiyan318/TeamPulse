package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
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

@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "server.address=127.0.0.1")
class ContributionTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    record Actor(String token, String username, long id) {}
    record Project(long pid, long team, long m1, long m2, long cycleId, long ruleId) {}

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
        String name = "c_" + UUID.randomUUID().toString().substring(0, 10);
        String pwd = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", pwd, "confirmPassword", pwd), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", pwd), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    String fmt(LocalDateTime t) { return t.format(FMT); }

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

    Map<String, Object> ruleInput(String name, long cycleId, Map<String, BigDecimal> weights, String cutoff) {
        return Map.of("name", name, "cycleId", cycleId, "algorithmVersion", "P4_V1",
                "dataCutoff", cutoff, "weights", weights, "paramsJson", "{\"planAsOf\":\"CYCLE_START\",\"dueBoundary\":\"END_OF_DAY\",\"qualityAggregation\":\"PER_TASK_EQUAL\",\"peerAggregation\":\"PER_REVIEWER_EQUAL\"}");
    }

    /** 建立教师+项目+小组（两名成员），并建立兼容的互评周期。 */
    Project fixture(Actor teacher, Actor a, Actor b, String cycleStart, String cycleEnd) throws Exception {
        long cid = call(teacher, "POST", "/courses", Map.of("name", "贡献课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "贡献项目", "goal", "R13", "startDate", "2026-10-01", "endDate", "2026-12-31",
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
        return new Project(pid, team, m1, m2, cycleId, 0);
    }

    @Test
    void ruleWeightCompatibilityAndFrozenInput() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var p = fixture(teacher, a, b, "2026-10-01 00:00:00", "2026-10-22 18:00:00");
        String cutoff = "2026-10-22 18:00:00";

        // 权重合计不为 1.0000 被拒
        Map<String, BigDecimal> bad = weights();
        bad.put("TASK_COMPLETION", new BigDecimal("0.30"));
        rawCall(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules",
                ruleInput("权重错误", p.cycleId(), bad, cutoff), 400);

        // 缺一项权重被拒
        Map<String, BigDecimal> missing = weights();
        missing.remove("TASK_DIFFICULTY");
        rawCall(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules",
                ruleInput("缺权重", p.cycleId(), missing, cutoff), 400);

        // 正确权重：创建成功，版本从 1 开始
        var rule = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules",
                ruleInput("候选规则", p.cycleId(), weights(), cutoff), 200);
        long ruleId = rule.get("id").asLong();
        assertEquals(1, rule.get("versionNo").asInt());
        assertEquals("DRAFT", rule.get("status").asString());
        assertFalse(rule.at("/weights/TASK_COMPLETION").asString().isEmpty());

        // 激活
        var activated = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules/" + ruleId + "/activate",
                null, 200);
        assertEquals("ACTIVE", activated.get("status").asString());

        // 第二个版本序号递增
        var rule2 = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/rules",
                ruleInput("候选规则2", p.cycleId(), weights(), cutoff), 200);
        assertEquals(2, rule2.get("versionNo").asInt());

        // 冻结评分输入（教师为成员1冻结）：无任务也应生成快照
        var snap = call(teacher, "POST", "/projects/" + p.pid() + "/contributions/snapshots",
                Map.of("ruleVersionId", ruleId, "cycleId", p.cycleId(), "memberId", p.m1(), "dataCutoff", cutoff), 200);
        assertTrue(snap.get("id").asLong() > 0);
        assertEquals("P4_V1", snap.get("algorithmVersion").asString());
        assertEquals("S1", snap.get("schemaVersion").asString());

        // 学生只能看自己的互评汇总，不能看他人
        call(a, "GET", "/projects/" + p.pid() + "/contributions/peer-summary?cycleId=" + p.cycleId()
                + "&memberId=" + p.m1(), null, 200);
        call(a, "GET", "/projects/" + p.pid() + "/contributions/peer-summary?cycleId=" + p.cycleId()
                + "&memberId=" + p.m2(), null, 403);
        // 教师可看任意成员汇总
        var teacherView = call(teacher, "GET", "/projects/" + p.pid() + "/contributions/peer-summary?cycleId="
                + p.cycleId() + "&memberId=" + p.m2(), null, 200);
        assertEquals(0, teacherView.get("validCount").asInt());
    }

    @Test
    void incompatibleAlgorithmRejected() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        // 建立非四维量表周期（量表 1～10），P4_V1 应不兼容
        long cid = call(teacher, "POST", "/courses", Map.of("name", "不兼容课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "不兼容项目", "goal", "R13", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(a.username, b.username)), 200);
        long team = t.get("id").asLong();
        var cyc = call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles",
                Map.of("name", "非标准量表", "startAt", "2026-10-01 00:00:00", "endAt", "2026-10-22 18:00:00",
                        "teamIds", List.of(team),
                        "indicators", List.of("协作配合", "沟通响应"),
                        "scaleMin", 1, "scaleMax", 10, "minValidReviews", 1, "visibility", "TEACHER"), 200);
        long cycleId = cyc.get("id").asLong();
        rawCall(teacher, "POST", "/projects/" + pid + "/contributions/rules",
                ruleInput("不兼容规则", cycleId, weights(), "2026-10-22 18:00:00"), 400);
    }
}
