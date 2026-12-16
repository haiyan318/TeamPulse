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
    void taskCreationScopeRetryHistoryAndPlan() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        long pid = createProject(teacher, course(teacher));
        String base = "/projects/" + pid + "/teams";
        var team = call(teacher, "POST", base, Map.of("name", "第一组", "usernames", List.of(a.username, b.username)), 200);
        long leader = team.at("/members/0/id").asLong();
        long second = team.at("/members/1/id").asLong();
        String group = base + "/" + team.get("id").asLong();
        call(teacher, "PUT", group + "/leader", Map.of("memberId", leader, "version", 1), 200);
        String path = group + "/tasks";
        var other = call(teacher, "POST", base, Map.of("name", "第二组", "usernames", List.of(b.username)), 200);
        String otherPath = base + "/" + other.get("id").asLong() + "/tasks";
        long outside = other.at("/members/0/id").asLong();
        var data = task(leader);
        call(a, "GET", otherPath, null, 403);
        call(a, "POST", otherPath, data, 403);
        call(b, "POST", path, data, 403);
        call(a, "POST", path, task(outside), 400);
        for (var invalid : List.of(Map.of("name", " "), Map.of("dueDate", "2026-09-01"),
                Map.of("difficulty", 6), Map.of("estHours", 1.02), Map.of("participants", List.of(outside)),
                Map.of("participants", List.of(leader)))) {
            var copy = task(leader);
            copy.putAll(invalid);
            call(a, "POST", path, copy, 400);
        }
        assertEquals(0, count("schedule_plan_version", pid));
        data.put("participants", List.of(second));
        JsonNode first;
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var left = pool.submit(() -> call(a, "POST", path, data, 200));
            var right = pool.submit(() -> call(a, "POST", path, data, 200));
            first = left.get();
            assertEquals(first, right.get());
        }
        long id = first.get("id").asLong();
        assertEquals("NOT_STARTED", first.get("status").asString());
        assertEquals(2, first.get("assignments").size());
        assertEquals(1, count("task", pid));
        assertEquals(1, count("schedule_plan_version", pid));
        assertEquals(1, count("schedule_plan_item", pid));
        var at = jdbc.queryForObject("SELECT effective_at FROM schedule_plan_version WHERE project_id=?",
                java.time.LocalDateTime.class, pid);
        assertEquals(1, call(b, "GET", path, null, 200).get("items").size());
        assertEquals(id, call(a, "GET", path + "/open/" + leader, null, 200).get(0).asLong());
        data.put("name", "冲突");
        call(a, "POST", path, data, 409);
        call(teacher, "POST", otherPath, task(outside), 200);
        assertEquals(3, count("schedule_plan_item", pid));
        var edit = task(second);
        edit.put("rowVersion", 1);
        var foreign = task(outside);
        foreign.put("rowVersion", 1);
        call(teacher, "PUT", otherPath + "/" + id, foreign, 403);
        call(a, "PUT", path + "/" + id, edit, 200);
        call(a, "PUT", path + "/" + id, edit, 409);
        assertEquals(0, call(a, "GET", path + "/open/" + leader, null, 200).size());
        assertEquals(second, call(a, "GET", path, null, 200).at("/items/0/assignments/0/memberId").asLong());
        var past = taskService.assignmentsAt(new org.example.teampulse.application.auth.AccountProfile(
                a.id, a.username, org.example.teampulse.domain.UserAccount.Role.STUDENT),
                pid, team.get("id").asLong(), id, at);
        assertEquals(leader, past.getFirst().memberId());
        assertEquals(0, call(a, "GET", path + "/" + id + "/assignments?at=2000-01-01%2000:00:00",
                null, 200).size());
        assertEquals(second, call(a, "GET", path + "/" + id + "/assignments?at=2099-01-01%2000:00:00",
                null, 200).at("/0/memberId").asLong());
        assertEquals(3, count("schedule_plan_item", pid));
        assertEquals(2, count("schedule_plan_version", pid));
        edit.put("rowVersion", 2);
        edit.put("dueDate", "2026-10-13");
        call(a, "PUT", path + "/" + id, edit, 200);
        assertEquals(5, count("schedule_plan_item", pid));
        assertEquals(2L, jdbc.queryForObject("SELECT schedule_state_version FROM project WHERE id=?", Long.class, pid));
        call(teacher, "POST", "/projects/" + pid + "/close", Map.of("version", 1), 200);
        call(a, "POST", path, task(second), 409);
        call(teacher, "GET", path, null, 200);
    }

    @Autowired org.example.teampulse.application.collaboration.TaskService taskService;

    private int count(String table, long pid) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE project_id=?", Integer.class, pid);
    }

    private Map<String,Object> task(long owner) {
        return new HashMap<>(Map.of("name", "原型设计", "description", "完成课程原型", "startDate", "2026-10-02",
                "dueDate", "2026-10-10", "priority", 3, "difficulty", 4, "estHours", 2.5,
                "ownerId", owner, "requestKey", UUID.randomUUID().toString()));
    }

    @Test
    void failedPlanInsertRollsBackTaskAndAssignment() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        long pid = createProject(teacher, course(teacher));
        String base = "/projects/" + pid + "/teams";
        var t = call(teacher, "POST", base, Map.of("name", "甲", "usernames", List.of(a.username)), 200);
        long member = t.at("/members/0/id").asLong();
        assertTrue(env.getRequiredProperty("spring.datasource.url").startsWith("jdbc:h2:mem:"));
        jdbc.execute("ALTER TABLE schedule_plan_item ADD CONSTRAINT fail_test CHECK (project_id <> " + pid + ")");
        try {
            call(teacher, "POST", base + "/" + t.get("id").asLong() + "/tasks", task(member), 503);
            assertEquals(0, count("task", pid));
            assertEquals(0, count("schedule_plan_version", pid));
            assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_assignment WHERE member_id=?", Integer.class, member));
        } finally {
            jdbc.execute("ALTER TABLE schedule_plan_item DROP CONSTRAINT fail_test");
        }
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
