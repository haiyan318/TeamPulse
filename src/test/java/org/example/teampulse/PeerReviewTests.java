package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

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
class PeerReviewTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();
    static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    record Actor(String token, String username, long id) {}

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
        String name = "p_" + UUID.randomUUID().toString().substring(0, 10);
        String pwd = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", pwd, "confirmPassword", pwd), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", pwd), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    String fmt(LocalDateTime t) { return t.format(FMT); }
    String openWindowStart() { return fmt(LocalDateTime.now().minusDays(1)); }
    String openWindowEnd() { return fmt(LocalDateTime.now().plusDays(1)); }

    Map<String, Object> cycleInput(String name, List<Long> teamIds, String start, String end) {
        return Map.of("name", name, "startAt", start, "endAt", end, "teamIds", teamIds,
                "indicators", List.of("COOP", "COMM"), "scaleMin", 1, "scaleMax", 5,
                "minValidReviews", 1, "visibility", "TEACHER");
    }

    Map<String, Object> submitInput(long cycleId, long teamId, long reviewee, String key, String comment) {
        Map<String, Object> body = new HashMap<>();
        body.put("cycleId", cycleId);
        body.put("teamId", teamId);
        body.put("revieweeId", reviewee);
        body.put("requestKey", key);
        body.put("comment", comment);
        body.put("scores", List.of(Map.of("indicatorCode", "COOP", "score", 4),
                Map.of("indicatorCode", "COMM", "score", 5)));
        return body;
    }

    @Test
    void cycleConfigFreezeSubmitAndValidation() throws Exception {
        var teacher = actor("TEACHER");
        var leader = actor("STUDENT");
        var peer = actor("STUDENT");
        var outsider = actor("STUDENT");
        var outsider2 = actor("STUDENT");

        long cid = call(teacher, "POST", "/courses", Map.of("name", "互评课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "互评项目", "goal", "R12", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t1 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(leader.username, peer.username)), 200);
        long team1 = t1.get("id").asLong();
        long m1 = t1.at("/members/0/id").asLong();
        long m2 = t1.at("/members/1/id").asLong();
        call(teacher, "PUT", "/projects/" + pid + "/teams/" + team1 + "/leader",
                Map.of("memberId", m1, "version", 1), 200);
        var t2 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "二组", "usernames", List.of(outsider.username, outsider2.username)), 200);
        long team2 = t2.get("id").asLong();
        long m3 = t2.at("/members/0/id").asLong();
        long m4 = t2.at("/members/1/id").asLong();

        // 教师创建周期：DRAFT，尚未冻结指纹
        var created = call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles",
                cycleInput("第一次互评", List.of(team1), openWindowStart(), openWindowEnd()), 200);
        long cycleId = created.get("id").asLong();
        assertEquals("DRAFT", created.get("status").asString());

        // 学生尚无开放周期可提交
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team1, m2, "k-early", "早交"), 400);

        // 教师开放：冻结策略并生成 64 位指纹
        var opened = call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles/" + cycleId + "/open",
                null, 200);
        assertEquals("OPEN", opened.get("status").asString());
        assertEquals(64, opened.get("policyFingerprint").asString().length());
        String frozen = opened.get("policyFingerprint").asString();

        // 重复开放被拒（仅草稿可开放）
        call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles/" + cycleId + "/open", null, 400);

        // 周期列表：教师与学生都可查
        assertFalse(call(teacher, "GET", "/projects/" + pid + "/peer-reviews/cycles", null, 200).isEmpty());
        assertFalse(call(leader, "GET", "/projects/" + pid + "/peer-reviews/cycles", null, 200).isEmpty());

        // 自评被拒
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team1, m1, "k-self", "自评"), 400);

        // 跨组被拒（二组不在适用范围）
        call(outsider, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team2, m4, "k-cross", "跨组"), 400);
        // 一组评价者把 teamId 填成二组：不属于该组
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team2, m2, "k-wrongteam", "错组"), 403);

        // 缺维度被拒
        Map<String, Object> missing = submitInput(cycleId, team1, m2, "k-missing", "缺项");
        missing.put("scores", List.of(Map.of("indicatorCode", "COOP", "score", 4)));
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit", missing, 400);

        // 分数越界被拒
        Map<String, Object> oob = submitInput(cycleId, team1, m2, "k-oob", "越界");
        oob.put("scores", List.of(Map.of("indicatorCode", "COOP", "score", 9),
                Map.of("indicatorCode", "COMM", "score", 5)));
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit", oob, 400);

        // 正常提交
        var receipt = call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team1, m2, "k-ok", "协作积极"), 200);
        long sid = receipt.get("submissionId").asLong();
        assertEquals(cycleId, receipt.get("cycleId").asLong());
        assertEquals("SUBMITTED", receipt.get("status").asString());

        // 幂等：同键同载荷返回原提交
        var replay = call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team1, m2, "k-ok", "协作积极"), 200);
        assertEquals(sid, replay.get("submissionId").asLong());

        // 幂等冲突：同键异载荷
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team1, m2, "k-ok", "载荷不同"), 400);

        // 重复评价：新键但已评价同一成员
        call(leader, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(cycleId, team1, m2, "k-dup", "再评一次"), 400);

        // 写入回执已记录
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM evaluation_write_request WHERE request_key=?",
                Integer.class, "k-ok"));

        // 窗口外周期：开放后提交被拒
        var future = call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles",
                cycleInput("未来互评", List.of(team1), fmt(LocalDateTime.now().plusDays(2)),
                        fmt(LocalDateTime.now().plusDays(3))), 200);
        long futureId = future.get("id").asLong();
        call(teacher, "POST", "/projects/" + pid + "/peer-reviews/cycles/" + futureId + "/open", null, 200);
        call(peer, "POST", "/projects/" + pid + "/peer-reviews/submit",
                submitInput(futureId, team1, m1, "k-future", "窗口外"), 400);

        // 指纹冻结后不因再次读取而改变
        var reread = call(teacher, "GET", "/projects/" + pid + "/peer-reviews/cycles", null, 200);
        JsonNode target = null;
        for (JsonNode n : reread) if (n.get("id").asLong() == cycleId) target = n;
        assertNotNull(target);
        assertEquals(frozen, target.get("policyFingerprint").asString());
    }
}
