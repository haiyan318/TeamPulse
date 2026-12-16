package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.*;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
class AuthFlowTests {
    @Autowired Environment env;
    @Autowired JsonMapper mapper;
    @Autowired JdbcTemplate jdbc;
    final HttpClient client = HttpClient.newHttpClient();
    final String name = "成员" + UUID.randomUUID();
    final String password = UUID.randomUUID().toString();

    private JsonNode call(String path, Map<String, String> body, String token, int status) throws Exception {
        return call(body == null ? "GET" : "POST", path, body, token, status);
    }

    private JsonNode call(String method, String path, Map<String, String> body, String token, int status) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"
                + env.getRequiredProperty("local.server.port") + "/api/" + path));
        if (token != null) request.header("Authorization", "Bearer " + token);
        if (body != null) request.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)));
        var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(status, response.statusCode(), path);
        assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
        assertFalse(response.body().contains(password));
        assertFalse(response.body().contains("passwordHash"));
        var json = mapper.readTree(response.body());
        assertTrue(json.has("code") && json.has("message") && json.has("data") && json.has("timestamp"));
        return json;
    }

    private JsonNode register() throws Exception {
        return call("auth/register", Map.of("username", " " + name + " ", "password", password,
                "confirmPassword", password, "role", "ADMIN"), null, 201).get("data");
    }

    private String login() throws Exception {
        return call("auth/login", Map.of("username", name, "password", password), null, 200)
                .get("data").get("token").asString();
    }

    @Test
    void studentLifecycleAndScope() throws Exception {
        var registered = register();
        assertEquals("STUDENT", registered.get("role").asString());
        assertEquals(name, registered.get("username").asString());
        String stored = jdbc.queryForObject("SELECT password_hash FROM user_account WHERE username=?", String.class, name);
        assertNotEquals(password, stored);
        var token = login();
        assertEquals(registered, call("auth/me", null, token, 200).get("data"));
        call("admin/accounts", null, token, 403);
        call("auth/logout", Map.of(), token, 200);
        call("auth/me", null, null, 401);
        call("auth/me", null, token, 200);
        jdbc.update("UPDATE user_account SET role='TEACHER' WHERE username=?", name);
        call("auth/me", null, token, 401);
        assertEquals("TEACHER", call("auth/me", null, login(), 200).get("data").get("role").asString());
    }

    @Test
    void onlyAdminCanMaintainOtherAccountsAndStaleUpdatesAreRejected() throws Exception {
        long operator = register().get("id").asLong();
        String target = "target" + UUID.randomUUID();
        var student = call("auth/register", Map.of("username", target, "password", password,
                "confirmPassword", password), null, 201).get("data");
        var targetCredentials = Map.of("username", target, "password", password);
        var studentToken = call("auth/login", targetCredentials, null, 200).at("/data/token").asString();
        String path = "admin/accounts/" + student.get("id").asLong();
        var update = Map.of("previousRole", "STUDENT", "previousStatus", "ACTIVE",
                "role", "TEACHER", "status", "ACTIVE");
        call("PUT", path, update, studentToken, 403);
        jdbc.update("UPDATE user_account SET role='ADMIN' WHERE id=?", operator);
        var admin = login();
        call("PUT", "admin/accounts/" + operator, update, admin, 400);
        call("admin/accounts?username=absent", null, admin, 404);
        var account = call("admin/accounts?username=" + target, null, admin, 200).get("data");
        assertEquals(4, account.size());
        assertEquals(student.get("id"), account.get("id"));
        assertEquals("TEACHER", call("PUT", path, update, admin, 200).at("/data/role").asString());
        call("auth/me", null, studentToken, 401);
        call("PUT", path, update, admin, 409);
        var teacherToken = call("auth/login", targetCredentials, null, 200).at("/data/token").asString();
        call("admin/accounts?username=" + target, null, teacherToken, 403);
        call("PUT", path, Map.of("previousRole", "TEACHER", "previousStatus", "ACTIVE",
                "role", "TEACHER", "status", "DISABLED"), admin, 200);
        call("auth/me", null, teacherToken, 401);
        call("auth/login", targetCredentials, null, 401);
    }

    @Test
    void databaseOutageReturnsServiceUnavailableDuringLoginAndProfileCheck() throws Exception {
        register();
        var token = login();
        assertEquals("jdbc:h2:mem:teampulse", jdbc.execute((org.springframework.jdbc.core.ConnectionCallback<String>)
                connection -> connection.getMetaData().getURL().split(";")[0]));
        jdbc.execute("ALTER TABLE user_account RENAME TO unavailable_account");
        try {
            var result = call("auth/me", null, token, 503);
            assertEquals("AUTH_UNAVAILABLE", result.get("code").asString());
            call("auth/login", Map.of("username", name, "password", password), null, 503);
        } finally {
            jdbc.execute("ALTER TABLE unavailable_account RENAME TO user_account");
        }
    }

    @Test
    void rejectsInvalidAndDuplicateRegistration() throws Exception {
        call("auth/register", Map.of("username", name, "password", password, "confirmPassword", "mismatch"), null, 400);
        call("auth/register", Map.of("username", " ", "password", password, "confirmPassword", password), null, 400);
        register();
        call("auth/register", Map.of("username", name, "password", password, "confirmPassword", password), null, 409);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM user_account WHERE username=?", Integer.class, name));
    }

    @Test
    void disabledAccountAndBadLoginShareFailure() throws Exception {
        var credentials = Map.of("username", name, "password", password);
        var absent = call("auth/login", credentials, null, 401);
        register();
        var wrong = call("auth/login", Map.of("username", name, "password", "wrong"), null, 401);
        var token = login();
        jdbc.update("UPDATE user_account SET status='DISABLED' WHERE username=?", name);
        var disabled = call("auth/login", credentials, null, 401);
        call("auth/me", null, token, 401);
        for (String key : new String[]{"code", "message"}) {
            assertEquals(absent.get(key), wrong.get(key));
            assertEquals(absent.get(key), disabled.get(key));
        }
    }
}
