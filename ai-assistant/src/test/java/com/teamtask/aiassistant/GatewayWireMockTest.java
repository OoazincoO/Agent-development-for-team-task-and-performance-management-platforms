package com.teamtask.aiassistant;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.teamtask.aiassistant.gateway.SampleOutputs;
import com.teamtask.aiassistant.security.HmacTokens;
import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.PostgresSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class GatewayWireMockTest {

    private static WireMockServer wireMock;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        PostgresSupport.apply(registry);
        if (wireMock == null) {
            wireMock = new WireMockServer(WireMockConfiguration.wireMockConfig().dynamicPort());
            wireMock.start();
        }
        registry.add("ai.gateway.mode", () -> "http");
        registry.add("ai.gateway.base-url", wireMock::baseUrl);
        registry.add("ai.business.mode", () -> "mock");
    }

    @AfterAll
    static void stop() {
        if (wireMock != null) {
            wireMock.stop();
        }
    }

    @LocalServerPort
    int port;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    HmacTokens tokens;
    @Autowired
    javax.sql.DataSource dataSource;

    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach
    void reset() {
        wireMock.resetAll();
    }

    @Test
    void businessRuleRepairDoesNotSendModelTextAndDropsConcreteModelNames() throws Exception {
        String cycle = SampleOutputs.decomposeCycle();
        wireMock.stubFor(post(urlEqualTo("/v1/chat/completions")).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "text/event-stream")
                .withHeader("X-Gateway-Request-Id", "01ARZ3NDEKTSV4RRFFQ69G5FAV")
                .withHeader("X-Model-Final", "chat:deepseek-flash")
                .withHeader("X-Degrade-Tier", "NONE")
                .withHeader("X-Config-Version", "7")
                .withHeader("X-Cache-Hit", "false")
                .withHeader("X-Cost-Cny", "0.010000")
                .withBody(sse(cycle))));
        ObjectNode repaired = mapper.createObjectNode();
        repaired.set("content", mapper.readTree(SampleOutputs.decomposeOk()));
        repaired.put("repair_retries", 1);
        repaired.put("repair_kind", "BUSINESS_RULE");
        wireMock.stubFor(post(urlEqualTo("/v1/chat/completions/repair")).willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withHeader("X-Model-Final", "chat:deepseek-flash")
                .withHeader("X-Config-Version", "7")
                .withBody(mapper.writeValueAsString(repaired))));

        HttpResponse<String> response = call();
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("\"status\":\"repairing\"") || response.body().contains("repairing"));
        assertTrue(response.body().contains("event:done") || response.body().contains("event: done"));

        var repair = wireMock.getAllServeEvents().stream()
                .filter(event -> event.getRequest().getUrl().contains("/repair"))
                .findFirst().orElseThrow();
        JsonNode body = mapper.readTree(repair.getRequest().getBodyAsString());
        assertEquals(Set.of("gateway_request_id", "trace_id", "feature", "violations"),
                Set.copyOf(java.util.stream.StreamSupport.stream(
                        java.util.Spliterators.spliteratorUnknownSize(body.fieldNames(), 0), false).toList()));
        assertTrue(body.get("violations").size() <= 5);
        assertFalse(body.toString().contains("澄清导出范围"));
        assertFalse(body.toString().toLowerCase().contains("deepseek"));

        String chat = wireMock.getAllServeEvents().stream()
                .filter(event -> event.getRequest().getUrl().equals("/v1/chat/completions"))
                .findFirst().orElseThrow().getRequest().getBodyAsString();
        JsonNode chatBody = mapper.readTree(chat);
        assertEquals("feature-default", chatBody.get("model").asText());
        assertEquals("对话模型", chatBody.get("metadata").get("logical_model").asText());
        assertFalse(chat.toLowerCase().contains("deepseek"));
        assertEquals("DECOMPOSE", wireMock.getAllServeEvents().getLast().getRequest().getHeader("X-AI-Feature") == null
                ? headerOfChat("X-AI-Feature") : headerOfChat("X-AI-Feature"));
    }

    @Test
    void budgetExhaustedBecomesSimplifiedTemplate() throws Exception {
        wireMock.stubFor(post(urlEqualTo("/v1/chat/completions")).willReturn(aResponse()
                .withStatus(429)
                .withHeader("Content-Type", "application/json")
                .withHeader("X-Degrade-Tier", "RULE_TEMPLATE")
                .withHeader("X-Degrade-Reason", "QUOTA_100")
                .withHeader("X-Model-Final", "RULE_TEMPLATE")
                .withBody("{\"code\":\"BUDGET_EXHAUSTED\",\"message\":\"budget\",\"traceId\":\"x\"}")));
        HttpResponse<String> response = call();
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.body().contains("SIMPLIFIED"));
        assertTrue(response.body().contains("QUOTA_100"));
        assertTrue(wireMock.getAllServeEvents().stream().noneMatch(event -> event.getRequest().getUrl().contains("/repair")));
    }

    private String headerOfChat(String name) {
        return wireMock.getAllServeEvents().stream()
                .filter(event -> "/v1/chat/completions".equals(event.getRequest().getUrl()))
                .findFirst().orElseThrow().getRequest().getHeader(name);
    }

    private HttpResponse<String> call() throws Exception {
        UserPrincipal principal = new UserPrincipal(42, 1, 7, "EMPLOYEE", 1, "张三", "SELF", Set.of(7L));
        String token = tokens.issue(principal, "local-demo-only-auth-secret", Instant.now().plus(Duration.ofHours(1)));
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/ai/v1/split"))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + token)
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"taskId\":1001}"))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String sse(String json) throws Exception {
        String delta = mapper.writeValueAsString(json);
        return "data: {\"choices\":[{\"delta\":{\"content\":" + delta + "}}]}\n\n"
                + "data: [DONE]\n\n"
                + "event: gateway\n"
                + "data: {\"schema_valid\":true,\"repair_retries\":0,\"usage\":{\"prompt_cache_hit_tokens\":3,\"prompt_cache_miss_tokens\":5,\"completion_tokens\":8}}\n\n";
    }
}
