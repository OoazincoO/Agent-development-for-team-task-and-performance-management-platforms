package com.teamtask.aiassistant.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ai.business.mode", havingValue = "http")
public class HttpOboTokenProvider implements OboTokenProvider {

    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();

    public HttpOboTokenProvider(AiProperties properties, ObjectMapper mapper, Clock clock) {
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
        String url = properties.getObo().getTokenExchangeUrl();
        if (url == null || url.isBlank()) {
            throw new IllegalStateException("AI_BUSINESS_MODE=http 必须配置 AI_TOKEN_EXCHANGE_URL，拒绝启动");
        }
    }

    @Override
    public DelegationToken exchange(UserPrincipal user, String subjectToken, Set<String> scopes, String traceId, Duration ttl) {
        if (subjectToken == null || subjectToken.isBlank()) {
            throw new AiException(AiErrorCode.UNAUTHORIZED, "未登录");
        }
        String url = properties.getObo().getTokenExchangeUrl();
        ObjectNode body = mapper.createObjectNode();
        body.put("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
        body.put("subject_token", subjectToken);
        body.put("subject_token_type", "urn:ietf:params:oauth:token-type:access_token");
        body.put("requested_token_type", "urn:ietf:params:oauth:token-type:access_token");
        body.put("actor", "ai-assistant");
        body.put("scope", String.join(" ", scopes));
        body.put("trace_id", traceId);
        body.put("reexchangeable", false);
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(3))
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 400) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "无法换取委托令牌");
            }
            JsonNode node = mapper.readTree(response.body());
            String accessToken = node.path("access_token").asText("");
            boolean reexchangeable = node.path("reexchangeable").asBoolean(true);
            if (accessToken.isBlank() || reexchangeable || accessToken.equals(subjectToken) || accessToken.startsWith("mock-obo")) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, "委托令牌无效");
            }
            int expires = node.path("expires_in").asInt((int) ttl.toSeconds());
            return new DelegationToken(user.tenantId(), user.userId(), traceId, Set.copyOf(scopes),
                    clock.instant().plusSeconds(Math.max(1, expires)), accessToken);
        } catch (AiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "令牌交换暂时不可用");
        }
    }
}
