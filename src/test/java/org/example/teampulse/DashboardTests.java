package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.time.LocalDate;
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
class DashboardTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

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
        String name = "d_" + UUID.randomUUID().toString().substring(0, 10);
        String pwd = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", pwd, "confirmPassword", pwd), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", pwd), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    long task(Actor a, long pid, long team, long owner, String name, String due) throws Exception {
        return call(a, "POST", "/projects/" + pid + "/teams/" + team + "/tasks",
                Map.of("name", name, "description", "看板测试", "startDate", "2026-10-01", "dueDate", due,
                        "priority", 2, "difficulty", 3, "estHours", 3.0, "plannedDays", 3, "ownerId", owner,
                        "requestKey", UUID.randomUUID().toString()), 200).get("id").asLong();
    }

    @Test
    void countsCompletionRateSnapshotRefreshDrillDownAndScopeIsolation() throws Exception {
        var teacher = actor("TEACHER");
        var leader = actor("STUDENT");
        var outsider = actor("STUDENT");

        long cid = call(teacher, "POST", "/courses", Map.of("name", "看板课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "看板项目", "goal", "R11", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t1 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(leader.username)), 200);
        long team1 = t1.get("id").asLong();
        long m1 = t1.at("/members/0/id").asLong();
        call(teacher, "PUT", "/projects/" + pid + "/teams/" + team1 + "/leader",
                Map.of("memberId", m1, "version", 1), 200);
        var t2 = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "二组", "usernames", List.of(outsider.username)), 200);
        long team2 = t2.get("id").asLong();
        long m2 = t2.at("/members/0/id").asLong();

        // 一组 4 项：1 项 DONE，1 项 CANCELLED，2 项 NOT_STARTED
        long done = task(leader, pid, team1, m1, "已完成", "2026-10-10");
        long cancelled = task(leader, pid, team1, m1, "已取消", "2026-10-11");
        task(leader, pid, team1, m1, "未开始A", "2026-10-12");
        task(leader, pid, team1, m1, "未开始B", "2026-10-13");
        jdbc.update("UPDATE task SET status='DONE' WHERE id=?", done);
        jdbc.update("UPDATE task SET status='CANCELLED' WHERE id=?", cancelled);
        // 二组 1 项（教师代建，二组成员非组长）
        task(teacher, pid, team2, m2, "二组任务", "2026-10-14");

        // 一组统计：active=3, done=1 -> 33.33%，cancelled=1
        var ov1 = call(leader, "GET", "/projects/" + pid + "/dashboard?teamId=" + team1, null, 200);
        assertEquals(3, ov1.get("activeTotal").asInt());
        assertEquals(1, ov1.at("/counts/DONE").asInt());
        assertEquals(1, ov1.at("/counts/CANCELLED").asInt());
        assertEquals("33.33", ov1.get("completionRate").asString());
        assertTrue(ov1.get("refreshed").asBoolean());

        // 快照复用：同范围同版本不刷新
        var ov2 = call(leader, "GET", "/projects/" + pid + "/dashboard?teamId=" + team1, null, 200);
        assertFalse(ov2.get("refreshed").asBoolean());
        assertEquals(ov1.get("evaluatedAt").asString(), ov2.get("evaluatedAt").asString());

        // 数据变化触发刷新：新增一组任务后 active 变化
        task(leader, pid, team1, m1, "新增", "2026-10-15");
        var ov3 = call(leader, "GET", "/projects/" + pid + "/dashboard?teamId=" + team1 + "&refresh=true", null, 200);
        assertTrue(ov3.get("refreshed").asBoolean());
        assertEquals(4, ov3.get("activeTotal").asInt());

        // 强刷也再次调用
        var ov4 = call(leader, "GET", "/projects/" + pid + "/dashboard?teamId=" + team1 + "&refresh=true", null, 200);
        assertTrue(ov4.get("refreshed").asBoolean());

        // 下钻：DONE 仅 1 条，总数与计数一致
        var doneDetail = call(leader, "GET", "/projects/" + pid + "/dashboard/detail?teamId=" + team1
                + "&status=DONE&pageNum=1&pageSize=10", null, 200);
        assertEquals(1, doneDetail.get("total").asLong());
        assertEquals(1, doneDetail.get("items").size());
        var cancelledDetail = call(leader, "GET", "/projects/" + pid + "/dashboard/detail?teamId=" + team1
                + "&status=CANCELLED&pageNum=1&pageSize=10", null, 200);
        assertEquals(1, cancelledDetail.get("total").asLong());

        // 权限边界：学生不能查询他组看板/明细
        call(leader, "GET", "/projects/" + pid + "/dashboard?teamId=" + team2, null, 403);
        call(leader, "GET", "/projects/" + pid + "/dashboard/detail?teamId=" + team2, null, 403);

        // 教师全项目统计：active = 4(一组) + 1(二组) = 5, done=1
        var all = call(teacher, "GET", "/projects/" + pid + "/dashboard", null, 200);
        assertEquals("ALL", all.get("scopeKey").asString());
        assertEquals(5, all.get("activeTotal").asInt());
        assertEquals(1, all.at("/counts/DONE").asInt());

        // 无有效任务时完成率为空（不适用）：新建空项目
        long emptyPid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "空项目", "goal", "无任务", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var empty = call(teacher, "GET", "/projects/" + emptyPid + "/dashboard", null, 200);
        assertEquals(0, empty.get("activeTotal").asInt());
        assertTrue(empty.get("completionRate").isNull());
    }
}
