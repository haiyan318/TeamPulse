package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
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
class GenerationTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}
    record Ctx(long pid, long cycleId, long ruleId, long m1, long m2) {}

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
        String name = "g_" + UUID.randomUUID().toString().substring(0, 10);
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
        long cid = call(teacher, "POST", "/courses", Map.of("name", "生成课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "生成项目", "goal", "R14", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(a.username, b.username)), 200);
        long team = t.get("id").asLong();
        long m1 = t.at("/members/0/id").asLong();
        long m2 = t.at("/members/1/id").asLong();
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
        return new Ctx(pid, cycleId, ruleId, m1, m2);
    }

    Map<String, Object> genInput(Ctx c, String key) {
        return Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(), "memberId", c.m1(),
                "dataCutoff", "2026-10-22 18:00:00", "requestKey", key);
    }

    @Test
    void generateInsufficientThenVersioningAndIdempotency() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);

        // 无任何协作事实：门槛不满足，结果为 DATA_INSUFFICIENT、参考总分为空。
        var gen1 = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/generate",
                genInput(c, "key-1"), 200);
        assertEquals("DATA_INSUFFICIENT", gen1.at("/result/status").asString());
        assertTrue(gen1.at("/result/refScore").isNull());
        assertFalse(gen1.get("publishable").asBoolean());
        long resultId = gen1.at("/result/id").asLong();

        // 同键同载荷幂等：返回同一结果版本
        var replay = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/generate",
                genInput(c, "key-1"), 200);
        assertEquals(resultId, replay.at("/result/id").asLong());

        // D05：该请求键既已成功，换载荷重放也必须返回首次成功的完整响应，不得再报错或新增版本。
        Map<String, Object> changed = new HashMap<>(genInput(c, "key-1"));
        changed.put("dataCutoff", "2026-10-23 18:00:00");
        var replayChanged = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/generate", changed, 200);
        assertEquals(resultId, replayChanged.at("/result/id").asLong());

        // D05：已有工作指针时换键首算返回已有版本，不新增版本（重新取数须走修正流程）
        var gen2 = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/generate",
                genInput(c, "key-2"), 200);
        assertEquals(1, gen2.at("/result/versionNo").asInt());
        assertEquals(resultId, gen2.at("/result/id").asLong());

        // 复核：读取当前工作版
        var review = call(teacher, "GET", "/projects/" + c.pid() + "/contributions/review?cycleId="
                + c.cycleId() + "&memberId=" + c.m1(), null, 200);
        assertEquals(1, review.at("/result/versionNo").asInt());
        assertEquals(6, review.get("scores").size());

        // 学生未发布时看不到本人结果
        var mine = call(a, "GET", "/projects/" + c.pid() + "/contributions/me?cycleId=" + c.cycleId(), null, 200);
        assertTrue(mine.isNull());
    }
}
