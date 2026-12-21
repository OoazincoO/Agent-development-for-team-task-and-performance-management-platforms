package com.teamtask.aiassistant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.audit.RecordingAuditSink;
import com.teamtask.aiassistant.support.PostgresSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=1",
        "spring.data.redis.password=",
        "spring.data.redis.timeout=200ms",
        "spring.data.redis.connect-timeout=200ms"
})
@ActiveProfiles("test")
class RedisUnavailableTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        PostgresSupport.apply(registry);
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", () -> "1");
        registry.add("spring.data.redis.password", () -> "");
    }

    @LocalServerPort
    int port;
    @Autowired
    HmacTokens tokens;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    RecordingAuditSink audits;

    @Test
    void redisUnavailableRejectsTheRequest() throws Exception {
        UserPrincipal user = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "张三", "SELF", Set.of(7L)).withJti("offline-jti");
        String token = tokens.issue(user, "local-demo-only-auth-secret", Instant.now().plusSeconds(600), "offline-jti");
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/ai/v1/capabilities"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("X-Request-Id", "redis-down")
                .GET().build();
        HttpResponse<String> response = HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, response.statusCode(), response.body());
        assertEquals("TOKEN_REVOKED", mapper.readTree(response.body()).get("code").asText());
        assertTrue(response.body().contains("traceId"));
        assertTrue(audits.events().stream().anyMatch(event ->
                "redis-down".equals(event.requestId())
                        && event.detailJson().contains("REVOCATION_STORE_UNAVAILABLE")));
    }
}
