package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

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
class CollaborationTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}

    JsonNode call(Actor actor, String method, String path, Object body, int expected) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + env.getRequiredProperty("local.server.port")
                + "/api" + path)).header("Content-Type", "application/json");
        if (actor != null) req.header("Authorization", "Bearer " + actor.token);
        req.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = client.send(req.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), method + " " + path);
        var json = mapper.readTree(response.body());
        assertTrue(json.has("message") && json.has("timestamp"));
        if (expected >= 400) assertTrue(json.get("data").isNull());
        return json.get("data");
    }

    Actor actor(String role) throws Exception {
        String name = "成员" + UUID.randomUUID();
        String password = UUID.randomUUID().toString();
        long id = call(null, "POST", "/auth/register",
                Map.of("username", name, "password", password, "confirmPassword", password), 201).get("id").asLong();
        jdbc.update("UPDATE user_account SET role=? WHERE id=?", role, id);
        String token = call(null, "POST", "/auth/login", Map.of("username", name, "password", password), 200)
                .get("token").asString();
        return new Actor(token, name, id);
    }

    long course(Actor teacher) throws Exception {
        return call(teacher, "POST", "/courses", Map.of("name", "软件工程", "term", "2026 秋"), 200)
                .get("id").asLong();
    }

    Map<String,Object> project(String name, String end, int version) {
        return Map.of("name", name, "goal", "完成项目", "startDate", "2026-10-01", "endDate", end,
                "milestones", List.of(Map.of("name", "验收", "dueDate", "2026-11-01")), "version", version);
    }

    long createProject(Actor teacher, long course) throws Exception {
        return call(teacher, "POST", "/courses/" + course + "/projects",
                project("协作平台", "2026-12-01", 0), 200).get("id").asLong();
    }

    @Test
    void ownerScopeAndInvalidInputs() throws Exception {
        var teacher = actor("TEACHER");
        var other = actor("TEACHER");
        var student = actor("STUDENT");
        long id = course(teacher);
        String path = "/courses/" + id;
        var change = Map.of("name", "设计", "term", "2026 秋", "version", 1);
        call(student, "POST", "/courses", change, 403);
        call(other, "PUT", path, change, 403);
        call(teacher, "PUT", path, change, 200);
        call(teacher, "PUT", path, change, 409);
        call(teacher, "GET", "/courses?pageNum=0", null, 400);
        assertEquals(0, call(other, "GET", "/courses", null, 200).get("items").size());
        path += "/projects";
        call(other, "POST", path, project("a", "2026-12-01", 0), 403);
        call(teacher, "POST", path, project(" ", "2026-12-01", 0), 400);
        call(teacher, "POST", path, project("a", "2026-09-01", 0), 400);
        call(teacher, "POST", path, project("a", "2026-10-31", 0), 400);
        assertEquals(0, call(teacher, "GET", path, null, 200).get("items").size());
        long pid = createProject(teacher, id);
        call(other, "GET", "/projects/" + pid, null, 403);
        call(student, "GET", "/projects/" + pid, null, 403);
        call(other, "POST", "/projects/" + pid + "/close", Map.of("version", 1), 403);
    }

    @Test
    void teamVisibilityAndLeadershipAreLocalToEachGroup() throws Exception {
        var teacher = actor("TEACHER");
        var stranger = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        long courseId = course(teacher);
        long pid = createProject(teacher, courseId);
        long other = createProject(teacher, courseId);
        String path = "/projects/" + pid + "/teams";
        var create = Map.of("name", "一组", "usernames", List.of(a.username, b.username));
        call(stranger, "POST", path, create, 403);
        call(a, "POST", path, create, 403);
        var first = call(teacher, "POST", path, create, 200);
        long id = first.get("id").asLong();
        long m1 = first.at("/members/0/id").asLong();
        long m2 = first.at("/members/1/id").asLong();
        var second = call(teacher, "POST", path, Map.of("name", "二组"), 200);
        String team2 = path + "/" + second.get("id").asLong();
        var add = Map.of("username", a.username, "version", 1);
        call(teacher, "POST", team2 + "/members", add, 200);
        call(teacher, "POST", team2 + "/members", add, 409);
        call(teacher, "POST", team2 + "/members", Map.of("username", a.username, "version", 2), 400);
        var leader = Map.of("memberId", m1, "version", 1);
        call(teacher, "PUT", "/projects/" + other + "/teams/" + id + "/leader", leader, 403);
        call(teacher, "PUT", team2 + "/leader", Map.of("memberId", m1, "version", 2), 403);
        assertThrows(org.springframework.dao.DataIntegrityViolationException.class, () ->
                jdbc.update("UPDATE team SET leader_id=? WHERE id=?", m1, second.get("id").asLong()));
        String route = path + "/" + id + "/leader";
        call(teacher, "PUT", route, leader, 200);
        call(a, "PUT", team2 + "/leader", leader, 403);
        var roles = call(a, "GET", path, null, 200);
        assertEquals("MEMBER", roles.at("/items/0/members/0/groupRole").asString());
        assertEquals("LEADER", roles.at("/items/1/members/0/groupRole").asString());
        assertEquals(1, call(b, "GET", path, null, 200).get("items").size());
        assertEquals(1, call(b, "GET", "/courses", null, 200).get("items").size());
        assertEquals(1, call(b, "GET", "/courses/" + courseId + "/projects", null, 200).get("items").size());
        call(b, "GET", "/projects/" + other, null, 403);
        call(b, "PUT", "/projects/" + pid, project("越权", "2026-12-01", 1), 403);
        var updated = call(teacher, "PUT", route, Map.of("memberId", m2, "version", 2), 200);
        assertEquals("MEMBER", updated.at("/members/0/groupRole").asString());
        assertEquals("LEADER", updated.at("/members/1/groupRole").asString());
        assertEquals(2, jdbc.queryForObject("""
                SELECT COUNT(*) FROM collaboration_change WHERE object_id=? AND action_name='LEADER_ASSIGNED'
                """, Integer.class, id));
        call(teacher, "POST", "/projects/" + pid + "/close", Map.of("version", 1), 200);
        call(teacher, "POST", path, create, 409);
        call(teacher, "PUT", route, Map.of("memberId", m1, "version", 3), 409);
        call(b, "GET", path, null, 200);
    }

    @Test
    void invalidRosterRollsBackWholeTeam() throws Exception {
        var teacher = actor("TEACHER");
        var student = actor("STUDENT");
        String path = "/projects/" + createProject(teacher, course(teacher)) + "/teams";
        for (String invalid : List.of(student.username, teacher.username, "missing", "异常\t用户")) {
            call(teacher, "POST", path, Map.of("name", "失败", "usernames", List.of(student.username, invalid)), 400);
        }
        assertEquals(0, call(teacher, "GET", path, null, 200).get("items").size());
        call(student, "GET", path, null, 403);
    }

    @Test
    void versionedChangesAndCloseKeepMilestones() throws Exception {
        var teacher = actor("TEACHER");
        long pid = createProject(teacher, course(teacher));
        String path = "/projects/" + pid;
        var change = project("新版", "2026-12-02", 1);
        call(teacher, "PUT", path, change, 200);
        call(teacher, "PUT", path, change, 409);
        call(teacher, "POST", path + "/close", Map.of("version", 1), 409);
        call(teacher, "POST", path + "/close", Map.of("version", 2), 200);
        call(teacher, "PUT", path, project("禁止", "2026-12-03", 3), 409);
        var saved = call(teacher, "GET", path, null, 200);
        assertEquals("CLOSED", saved.get("status").asString());
        assertEquals("新版", saved.get("name").asString());
        assertEquals("2026-11-01", saved.at("/milestones/0/dueDate").asString());
        assertEquals(3, jdbc.queryForObject("""
                SELECT COUNT(*) FROM collaboration_change WHERE object_id=? AND action_name LIKE 'PROJECT_%'
                """, Integer.class, pid));
    }
}
