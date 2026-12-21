package com.teamtask.aiassistant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.audit.RecordingAuditSink;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class JtiRevocationTest {

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        com.teamtask.aiassistant.support.PostgresSupport.apply(registry);
    }

    @LocalServerPort
    int port;
    @Autowired
    HmacTokens tokens;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    StringRedisTemplate redis;
    @Autowired
    RecordingAuditSink audits;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void unrevokedJtiIsAccepted() throws Exception {
        HttpResponse<String> response = get(issue("live-jti"), "live-req");
        assertEquals(200, response.statusCode(), response.body());
    }

    @Test
    void revokedJtiReturns401AndIsAudited() throws Exception {
        String jti = "revoked-jti";
        redis.opsForValue().set(RedisRevokedJtiStore.PREFIX + jti, "1", Duration.ofMinutes(15));
        HttpResponse<String> response = get(issue(jti), "revoked-req");
        assertEquals(401, response.statusCode(), response.body());
        JsonNode body = mapper.readTree(response.body());
        assertEquals("TOKEN_REVOKED", body.get("code").asText());
        assertEquals("登录已失效", body.get("message").asText());
        assertTrue(body.hasNonNull("traceId"));
        assertTrue(audits.events().stream().anyMatch(event ->
                "revoked-req".equals(event.requestId())
                        && "ai.auth.rejected".equals(event.action())
                        && event.detailJson().contains("REVOKED_JTI")));
    }

    @Test
    void missingJtiReturns401() throws Exception {
        UserPrincipal user = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "张三", "SELF", Set.of(7L));
        String token = tokens.issue(user, "local-demo-only-auth-secret", Instant.now().plusSeconds(600), null);
        HttpResponse<String> response = get("Bearer " + token, "missing-jti");
        assertEquals(401, response.statusCode(), response.body());
        JsonNode body = mapper.readTree(response.body());
        assertEquals("TOKEN_REVOKED", body.get("code").asText());
        assertTrue(body.hasNonNull("traceId"));
        assertTrue(audits.events().stream().anyMatch(event ->
                "missing-jti".equals(event.requestId()) && event.detailJson().contains("MISSING_JTI")));
    }

    @Test
    void blankJtiReturns401() throws Exception {
        UserPrincipal user = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "张三", "SELF", Set.of(7L));
        String token = tokens.issue(user, "local-demo-only-auth-secret", Instant.now().plusSeconds(600), "   ");
        HttpResponse<String> response = get("Bearer " + token, "blank-jti");
        assertEquals(401, response.statusCode(), response.body());
        assertTrue(mapper.readTree(response.body()).get("code").asText().equals("TOKEN_REVOKED"));
    }

    private String issue(String jti) {
        UserPrincipal user = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "张三", "SELF", Set.of(7L)).withJti(jti);
        return "Bearer " + tokens.issue(user, "local-demo-only-auth-secret", Instant.now().plusSeconds(600), jti);
    }

    private HttpResponse<String> get(String auth, String requestId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/ai/v1/capabilities"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", auth)
                .header("X-Request-Id", requestId)
                .GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
