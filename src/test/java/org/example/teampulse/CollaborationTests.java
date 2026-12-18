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
    void guardedStatusTransitionsKeepIndependentHistory() throws Exception {
        var teacher = actor("TEACHER");
        var owner = actor("STUDENT");
        var viewer = actor("STUDENT");
        long pid = createProject(teacher, course(teacher));
        String base = "/projects/" + pid + "/teams";
        var group = call(teacher, "POST", base, Map.of("name", "状态组",
                "usernames", List.of(owner.username, viewer.username)), 200);
        long member = group.at("/members/0/id").asLong();
        String tasks = base + "/" + group.get("id").asLong() + "/tasks";
        long id = call(teacher, "POST", tasks, task(member), 200).get("id").asLong();
        String detail = tasks + "/" + id;
        String path = detail + "/status";
        var start = Map.of("target", "IN_PROGRESS", "rowVersion", 1);
        call(viewer, "POST", path, start, 403);
        call(owner, "POST", path, Map.of("target", "DONE", "rowVersion", 1), 409);
        var started = call(owner, "POST", path, start, 200);
        assertEquals("IN_PROGRESS", started.at("/task/status").asString());
        call(owner, "POST", path, start, 409);
        call(owner, "POST", path, Map.of("target", "REVIEWING", "rowVersion", 2), 409);
        call(owner, "POST", path, Map.of("target", "PAUSED", "rowVersion", 2), 400);
        call(owner, "POST", path, Map.of("target", "PAUSED", "rowVersion", 2, "reason","设备维护"), 200);
        long pre = call(teacher, "POST", tasks, task(member), 200).get("id").asLong();
        jdbc.update("INSERT INTO task_dependency(project_id,pre_task_id,task_id,created_by) VALUES (?,?,?,?)",
                pid, pre, id, teacher.id);
        var resume = Map.of("target", "IN_PROGRESS", "rowVersion", 3);
        call(owner, "POST", path, resume, 409);
        var paused = call(owner, "GET", detail, null, 200);
        assertEquals("PAUSED", paused.at("/task/status").asString());
        assertTrue(paused.get("blocked").asBoolean());
        assertEquals("设备维护", paused.at("/history/0/reason").asString());
        assertEquals(3, paused.get("history").size());
        jdbc.update("DELETE FROM task_dependency WHERE task_id=?", id);
        call(owner, "POST", path, resume, 200);
        var cancel = Map.of("target", "CANCELLED", "rowVersion", 4, "reason", "范围调整");
        call(owner, "POST", path, cancel, 403);
        call(teacher, "POST", path, cancel, 200);
        var restored = call(teacher, "POST", path,
                Map.of("target", "NOT_STARTED", "rowVersion", 5, "reason", "重新排期"), 200);
        assertEquals(6, restored.get("history").size());
        assertEquals(2, count("schedule_plan_version", pid));
        assertEquals("CANCELLED", restored.at("/history/0/fromStatus").asString());
        assertEquals(teacher.id, restored.at("/history/0/operatorId").asLong());
        call(teacher, "POST", "/projects/" + pid + "/close", Map.of("version",1), 200);
        call(teacher, "POST", path, Map.of("target","IN_PROGRESS","rowVersion",6), 409);
        assertEquals(0, call(owner, "GET", detail, null, 200).get("allowed").size());
    }

    @Test
    void restoringCancelledTaskAfterDepartureRequiresAnActiveSuccessor() throws Exception {
        var teacher = actor("TEACHER");
        var outgoing = actor("STUDENT");
        var next = actor("STUDENT");
        String base = "/projects/" + createProject(teacher, course(teacher)) + "/teams";
        var group = call(teacher, "POST", base, Map.of("name", "恢复组",
                "usernames", List.of(outgoing.username, next.username)), 200);
        long from = group.at("/members/0/id").asLong();
        long to = group.at("/members/1/id").asLong();
        String team = base + "/" + group.get("id").asLong();
        String tasks = team + "/tasks";
        String task = tasks + "/" + call(teacher, "POST", tasks, task(from), 200).get("id").asLong();
        call(teacher, "POST", task + "/status", Map.of("target","CANCELLED","rowVersion",1,"reason","延期"), 200);
        call(teacher, "POST", team + "/members/" + from + "/leave", Map.of("version",1,"assignments",List.of()), 200);
        call(teacher, "POST", task + "/status", Map.of("target","NOT_STARTED","rowVersion",2,
                "reason","重启","successorMemberId",from), 400);
        assertEquals("CANCELLED", call(teacher, "GET", task, null, 200).at("/task/status").asString());
        var restored = call(teacher, "POST", task + "/status", Map.of("target","NOT_STARTED","rowVersion",2,
                "reason","重启","successorMemberId",to), 200);
        assertEquals("NOT_STARTED", restored.at("/task/status").asString());
        assertEquals(to, restored.at("/task/assignments/0/memberId").asLong());
        assertEquals(3, restored.get("history").size());
    }

    @Test
    void incompleteOrStaleHandoverPreservesMembershipAndEveryOriginalAssignment() throws Exception {
        var teacher = actor("TEACHER");
        var outgoing = actor("STUDENT");
        var next = actor("STUDENT");
        long pid = createProject(teacher, course(teacher));
        String base = "/projects/" + pid + "/teams";
        var group = call(teacher, "POST", base, Map.of("name", "交接组",
                "usernames", List.of(outgoing.username, next.username)), 200);
        long from = group.at("/members/0/id").asLong();
        long to = group.at("/members/1/id").asLong();
        String team = base + "/" + group.get("id").asLong();
        String tasks = team + "/tasks";
        String member = team + "/members/" + from;
        var input = task(from);
        input.put("participants", List.of(to));
        long a = call(teacher, "POST", tasks, input, 200).get("id").asLong();
        long b = call(teacher, "POST", tasks, task(from), 200).get("id").asLong();
        assertEquals(2, call(teacher, "GET", member + "/handover", null, 200).get("tasks").size());
        var first = Map.of("taskId", a, "successorMemberId", to, "taskVersion", 1);
        var last = Map.of("taskId", b, "successorMemberId", to, "taskVersion", 1);
        var valid = Map.of("version", 1, "assignments", List.of(first, last));
        call(outgoing, "POST", member + "/leave", valid, 403);
        call(teacher, "POST", member + "/leave", Map.of("version", 1, "assignments", List.of(first)), 400);
        call(teacher, "POST", member + "/leave", Map.of("version", 1, "assignments", List.of(first,
                Map.of("taskId", b, "successorMemberId", from, "taskVersion", 1))), 400);
        call(next, "POST", tasks + "/" + a + "/status", Map.of("target","IN_PROGRESS","rowVersion",1), 200);
        call(teacher, "POST", member + "/leave", valid, 409);
        var current = Map.of("taskId", a, "successorMemberId", to, "taskVersion", 2);
        call(teacher, "POST", member + "/leave", Map.of("version", 1, "assignments", List.of(current,
                Map.of("taskId", b, "successorMemberId", to, "taskVersion", 9))), 409);
        assertEquals(2, call(outgoing, "GET", tasks + "/open/" + from, null, 200).size());
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM task_handover WHERE from_member_id=?", Integer.class, from));
        var after = call(teacher, "POST", member + "/leave",
                Map.of("version", 1, "assignments", List.of(current,last)), 200);
        assertEquals(1, after.get("members").size());
        call(outgoing, "GET", tasks, null, 403);
        assertEquals(2, call(next, "GET", tasks + "/open/" + to, null, 200).size());
        assertEquals(1, call(next, "GET", tasks + "/" + a, null, 200).at("/task/assignments").size());
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM task_handover WHERE from_member_id=?", Integer.class, from));
        assertEquals(2, jdbc.queryForObject("SELECT COUNT(*) FROM task_assignment WHERE member_id=? AND is_main", Integer.class, from));
    }

    @Test
    void leavingParticipantDropsOutOfCurrentWorkButRemainsInHistory() throws Exception {
        var teacher = actor("TEACHER");
        var owner = actor("STUDENT");
        var participant = actor("STUDENT");
        var next = actor("STUDENT");
        long pid = createProject(teacher, course(teacher));
        String base = "/projects/" + pid + "/teams";
        var group = call(teacher, "POST", base, Map.of("name", "分工组",
                "usernames", List.of(owner.username, participant.username, next.username)), 200);
        long from = group.at("/members/0/id").asLong();
        long leaving = group.at("/members/1/id").asLong();
        long to = group.at("/members/2/id").asLong();
        String team = base + "/" + group.get("id").asLong();
        String tasks = team + "/tasks";
        var input = task(from);
        input.put("participants", List.of(leaving, to));
        long id = call(teacher, "POST", tasks, input, 200).get("id").asLong();
        String detail = tasks + "/" + id;
        call(owner, "POST", detail + "/status", Map.of("target","IN_PROGRESS","rowVersion",1), 200);
        String member = team + "/members/" + leaving;
        assertEquals(0, call(teacher, "GET", member + "/handover", null, 200).get("tasks").size());
        call(teacher, "POST", member + "/leave", Map.of("version",1,"assignments",List.of()), 200);
        var current = call(owner, "GET", detail, null, 200);
        assertEquals(2, current.at("/task/assignments").size());
        assertEquals(to, current.at("/task/assignments/1/memberId").asLong());
        assertEquals(3, current.at("/task/rowVersion").asLong());
        assertEquals(2, current.get("history").size());
        assertEquals(2, call(owner, "GET", detail + "/assignments?at=2099-01-01%2000:00:00", null, 200).size());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM task_assignment WHERE task_id=? AND member_id=? AND revision=1",
                Integer.class, id, leaving));
        var transfer = Map.of("taskId", id, "successorMemberId", to, "taskVersion", 3);
        call(teacher, "POST", team + "/members/" + from + "/leave",
                Map.of("version",2,"assignments",List.of(transfer)), 200);
        var updated = call(next, "GET", tasks, null, 200).at("/items/0/assignments");
        assertEquals(1, updated.size());
        assertEquals(to, updated.at("/0/memberId").asLong());
        assertEquals(1, count("schedule_plan_version", pid));
    }

    @Test
    void restoreAfterReplanningIncludesTaskAndExcludesFormerParticipants() throws Exception {
        var teacher = actor("TEACHER");
        var owner = actor("STUDENT");
        var participant = actor("STUDENT");
        long pid = createProject(teacher, course(teacher));
        String base = "/projects/" + pid + "/teams";
        var group = call(teacher, "POST", base, Map.of("name", "排期组",
                "usernames", List.of(owner.username, participant.username)), 200);
        long from = group.at("/members/0/id").asLong();
        long leaving = group.at("/members/1/id").asLong();
        String team = base + "/" + group.get("id").asLong();
        String tasks = team + "/tasks";
        var input = task(from);
        input.put("participants", List.of(leaving));
        input.put("plannedDays", 3);
        long id = call(teacher, "POST", tasks, input, 200).get("id").asLong();
        String status = tasks + "/" + id + "/status";
        call(teacher, "POST", status, Map.of("target","CANCELLED","rowVersion",1,"reason","延期"), 200);
        call(teacher, "POST", team + "/members/" + leaving + "/leave", Map.of("version",1), 200);
        call(teacher, "POST", tasks, task(from), 200);
        var restore = Map.of("target","NOT_STARTED","rowVersion",2,"reason","重启");
        // 阻止恢复任务写入新计划，确认状态、分工和历史一起撤销。
        assertTrue(env.getRequiredProperty("spring.datasource.url").startsWith("jdbc:h2:mem:"));
        long firstPlan = jdbc.queryForObject("SELECT MIN(id) FROM schedule_plan_version WHERE project_id=?", Long.class, pid);
        jdbc.execute("ALTER TABLE schedule_plan_item ADD CONSTRAINT fail_restore CHECK (task_id <> " + id
                + " OR plan_version_id = " + firstPlan + ")");
        try {
            call(teacher, "POST", status, restore, 503);
            var unchanged = call(owner, "GET", tasks + "/" + id, null, 200);
            assertEquals("CANCELLED", unchanged.at("/task/status").asString());
            assertEquals(2, unchanged.get("history").size());
            assertEquals(2, unchanged.at("/task/assignments").size());
            assertEquals(2, count("schedule_plan_version", pid));
        } finally {
            jdbc.execute("ALTER TABLE schedule_plan_item DROP CONSTRAINT fail_restore");
        }
        var restored = call(teacher, "POST", status, restore, 200);
        assertEquals(3, count("schedule_plan_version", pid));
        assertEquals(4, count("schedule_plan_item", pid));
        assertEquals(1, jdbc.queryForObject("""
                SELECT COUNT(*) FROM project p JOIN schedule_plan_item i ON i.plan_version_id=p.current_plan_version_id
                WHERE p.id=? AND i.task_id=? AND i.planned_days=3 AND i.est_hours_snapshot=2.5
                """, Integer.class, pid, id));
        assertEquals(4L, jdbc.queryForObject("SELECT schedule_state_version FROM project WHERE id=?", Long.class, pid));
        assertEquals(1, restored.at("/task/assignments").size());
        assertEquals(1, call(owner, "GET", tasks + "/" + id + "/assignments?at=2099-01-01%2000:00:00", null, 200).size());
        call(teacher, "POST", status, restore, 409);
        assertEquals(3, count("schedule_plan_version", pid));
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
