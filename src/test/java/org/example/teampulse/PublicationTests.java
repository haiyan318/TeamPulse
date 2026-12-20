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
class PublicationTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();

    record Actor(String token, String username, long id) {}
    record Ctx(long pid, long cycleId, long ruleId, long m1, long m2, long account1, long team) {}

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
        String name = "pub_" + UUID.randomUUID().toString().substring(0, 8);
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
        long cid = call(teacher, "POST", "/courses", Map.of("name", "发布课", "term", "2026 秋"), 200).get("id").asLong();
        long pid = call(teacher, "POST", "/courses/" + cid + "/projects",
                Map.of("name", "发布项目", "goal", "R15", "startDate", "2026-10-01", "endDate", "2026-12-31",
                        "milestones", List.of(), "version", 0), 200).get("id").asLong();
        var t = call(teacher, "POST", "/projects/" + pid + "/teams",
                Map.of("name", "一组", "usernames", List.of(a.username, b.username)), 200);
        long team = t.get("id").asLong();
        long m1 = t.at("/members/0/id").asLong();
        long m2 = t.at("/members/1/id").asLong();
        long account1 = t.at("/members/0/accountId").asLong();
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
        return new Ctx(pid, cycleId, ruleId, m1, m2, account1, team);
    }

    long insertReturningId(String sql, Object... values) {
        var keys = new org.springframework.jdbc.support.GeneratedKeyHolder();
        jdbc.update(conn -> {
            var ps = conn.prepareStatement(sql, new String[]{"id"});
            for (int i = 0; i < values.length; i++) ps.setObject(i + 1, values[i]);
            return ps;
        }, keys);
        return Objects.requireNonNull(keys.getKey()).longValue();
    }

    void seedFacts(Ctx c, Actor teacher) {
        // 一个已到期、按期完成、有有效记录与成果质量分的责任任务
        String rk = "seed-" + UUID.randomUUID();
        long task = insertReturningId("""
                INSERT INTO task(project_id,team_id,name,description,priority,difficulty,est_hours,
                    start_date,due_date,owner_id,status,created_by,request_key,request_hash,created_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, c.pid(), c.team(), "任务甲", "发布测试", 2, 3, 4.0,
                java.sql.Date.valueOf("2026-10-01"), java.sql.Date.valueOf("2026-10-10"),
                c.m1(), "DONE", teacher.id(), rk, "h" + rk, "2026-10-01 00:00:00");
        // D13：截止时必须能确认分工与状态历史，否则来源不完整、相关项记缺失。
        jdbc.update("INSERT INTO task_assignment(task_id,member_id,is_main,revision,effective_at,operator_id,difficulty)"
                + " VALUES (?,?,true,1,'2026-10-01 00:00:00',?,3)", task, c.m1(), teacher.id());
        jdbc.update("INSERT INTO task_status_history(task_id,from_status,to_status,reason,operator_id,changed_at,row_version)"
                + " VALUES (?,'REVIEWING','DONE','test',?,'2026-10-09 10:00:00',2)", task, teacher.id());
        // 有效成果（APPROVED）
        String erk = "ev-" + UUID.randomUUID();
        long evidence = insertReturningId("""
                INSERT INTO evidence(task_id,version_no,submitter_id,title,summary,kind,status,request_key,request_hash,created_at,submitted_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?)
                """, task, 1, c.account1(), "成果", "已完成", "LINK", "APPROVED",
                erk, "h" + erk, "2026-10-08 10:00:00", "2026-10-08 10:00:00");
        // 完成性审核 + 质量分 4
        jdbc.update("""
                INSERT INTO review_record(task_id,evidence_id,evidence_version,action,reviewer_id,quality_score,task_row_version,created_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, task, evidence, 1, "APPROVE", teacher.id(), 4, 1, "2026-10-09 10:00:00");
        // 有效工作记录
        String wrk = "wl-" + UUID.randomUUID();
        jdbc.update("""
                INSERT INTO work_log(task_id,author_id,content,hours_spent,problems,next_plan,verify_status,verified_by,verified_at,request_key,request_hash,created_at,updated_at)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, task, c.account1(), "完成开发", 4.0, "无", "无", "VERIFIED", teacher.id(),
                "2026-10-08 10:00:00", wrk, "h" + wrk, "2026-10-08 10:00:00", "2026-10-08 10:00:00");
        // 一份四维互评（5/5/4/4，均值 4.5）
        long sub = insertReturningId("""
                INSERT INTO peer_review_submission(cycle_id,project_id,reviewer_id,reviewee_id,comment,request_key,payload_hash,submitted_at)
                VALUES (?,?,?,?,?,?,?,?)
                """, c.cycleId(), c.pid(), c.m2(), c.m1(), "积极", "pr-" + UUID.randomUUID(),
                "ph" + UUID.randomUUID(), "2026-10-15 10:00:00");
        int[] scores = {5, 5, 4, 4};
        String[] dims = {"协作配合", "沟通响应", "成果质量", "责任承担"};
        for (int i = 0; i < 4; i++) {
            jdbc.update("INSERT INTO peer_review(submission_id,indicator_code,score) VALUES (?,?,?)", sub, dims[i], scores[i]);
        }
        // D02：既有任务必须有周期起点生效的计划基线，缺基线时不得退回任务日期。
        long plan = insertReturningId(
                "INSERT INTO schedule_plan_version(project_id,version_no,effective_at,created_by) VALUES (?,1,'2026-10-01 00:00:00',?)",
                c.pid(), teacher.id());
        jdbc.update("""
                INSERT INTO schedule_plan_item(plan_version_id,project_id,task_id,planned_start_date,planned_due_date,planned_days,est_hours_snapshot)
                SELECT ?,project_id,id,'2026-10-01','2026-10-10',6,4 FROM task WHERE project_id=?
                """, plan, c.pid());
    }

    @Test
    void generatePublishAndRead() throws Exception {
        var teacher = actor("TEACHER");
        var a = actor("STUDENT");
        var b = actor("STUDENT");
        var c = fixture(teacher, a, b);
        seedFacts(c, teacher);

        // 生成：门槛满足，DRAFT
        var gen = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/generate",
                Map.of("ruleVersionId", c.ruleId(), "cycleId", c.cycleId(), "memberId", c.m1(),
                        "dataCutoff", "2026-10-22 18:00:00", "requestKey", "gen-pub"), 200);
        assertEquals("DRAFT", gen.at("/result/status").asString());
        assertTrue(gen.get("publishable").asBoolean());
        assertNotNull(gen.at("/result/refScore"));
        long resultId = gen.at("/result/id").asLong();

        // 未发布：学生看不到本人结果
        assertTrue(call(a, "GET", "/projects/" + c.pid() + "/contributions/me?cycleId=" + c.cycleId(), null, 200).isNull());

        // 发布
        var pub = call(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId="
                + c.cycleId() + "&resultId=" + resultId + "&requestKey=pub-1", null, 200);
        assertEquals(resultId, pub.get("resultId").asLong());

        // 并发/重复发布：同结果不可再发布（409 CONFLICT）
        rawCall(teacher, "POST", "/projects/" + c.pid() + "/contributions/publish?cycleId="
                + c.cycleId() + "&resultId=" + resultId + "&requestKey=pub-2", null, 409);

        // 学生现在可见本人结果
        var mine = call(a, "GET", "/projects/" + c.pid() + "/contributions/me?cycleId=" + c.cycleId(), null, 200);
        assertEquals(resultId, mine.get("resultId").asLong());
        assertNotNull(mine.get("publishedAt"));
        assertEquals(6, mine.get("scores").size());

        // 已发布集合：分母含 2 名成员，含 1 条发布
        var set = call(teacher, "GET", "/projects/" + c.pid() + "/contributions/publication-set?cycleId=" + c.cycleId(), null, 200);
        assertEquals(2, set.get("denominator").asInt());
        assertEquals(1, set.get("entries").size());
        assertFalse(set.get("publicationSetId").asString().isEmpty());

        // 学生查询集合仅限本组
        var setStudent = call(a, "GET", "/projects/" + c.pid() + "/contributions/publication-set?cycleId=" + c.cycleId(), null, 200);
        assertEquals(c.team(), setStudent.get("teamId").asLong());
    }
}
