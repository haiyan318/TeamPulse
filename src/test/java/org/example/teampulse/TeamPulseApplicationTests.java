package org.example.teampulse;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import tools.jackson.databind.json.JsonMapper;

@org.springframework.test.context.ActiveProfiles("test")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "server.address=127.0.0.1")
class TeamPulseApplicationTests {
    @Autowired Environment environment;
    @Autowired JsonMapper mapper;

    @Test
    void rejectsAnonymousAndInvalidTokensWithoutCreatingSessions() throws Exception {
        var address = URI.create("http://127.0.0.1:" + environment.getRequiredProperty("local.server.port") + "/api/probe");
        var client = HttpClient.newHttpClient();
        for (String token : new String[]{"", "Bearer invalid"}) {
            var request = HttpRequest.newBuilder(address);
            if (!token.isEmpty()) request.header("Authorization", token);
            var response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(401, response.statusCode());
            assertTrue(response.headers().firstValue("Set-Cookie").isEmpty());
            var json = mapper.readTree(response.body());
            assertEquals(4, json.size());
            assertEquals("UNAUTHORIZED", json.get("code").asString());
            assertTrue(json.get("data").isNull());
            assertFalse(json.get("message").asString().isBlank());
            var timestamp = LocalDateTime.parse(json.get("timestamp").asString(),
                    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
            assertTrue(timestamp.isAfter(LocalDateTime.now(ZoneId.of("Asia/Shanghai")).minusMinutes(1)));
        }
    }

    @Test
    void formatsUtcInstantsInShanghaiTime() {
        assertEquals("\"2026-12-17 00:00:00\"", mapper.writeValueAsString(Instant.parse("2026-12-16T16:00:00Z")));
    }
}
