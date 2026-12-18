package com.teamtask.aiassistant.business;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.business.BusinessPorts.BusinessReadClient;
import com.teamtask.aiassistant.business.BusinessPorts.BusinessWriteClient;
import com.teamtask.aiassistant.business.BusinessPorts.CommitResult;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.DelegationToken;
import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ai.business.mode", havingValue = "http")
public class HttpBusinessClient implements BusinessReadClient, BusinessWriteClient {

    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final CircuitBreaker breaker = CircuitBreaker.of("business", CircuitBreakerConfig.custom()
            .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.TIME_BASED)
            .slidingWindowSize(10)
            .minimumNumberOfCalls(4)
            .failureRateThreshold(50)
            .waitDurationInOpenState(Duration.ofSeconds(30))
            .permittedNumberOfCallsInHalfOpenState(3)
            .build());

    public HttpBusinessClient(AiProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
    }

    @Override
    public JsonNode getTask(DelegationToken token, long taskId, String scenario) {
        return send(token, "GET", "/api/v1/tasks/" + taskId, null, null);
    }

    @Override
    public JsonNode searchTasks(DelegationToken token, JsonNode args, String scenario) {
        StringBuilder path = new StringBuilder("/api/v1/tasks");
        if (args != null && args.has("status")) {
            path.append("?status=").append(args.path("status").asText());
        }
        return send(token, "GET", path.toString(), null, null);
    }

    @Override
    public JsonNode dayActivity(DelegationToken token, LocalDate date, String scenario) {
        return send(token, "GET", "/api/v1/me/day-activity?date=" + date, null, null);
    }

    @Override
    public CommitResult createSubtasks(DelegationToken token, long parentId, JsonNode subtasks, String idempotencyKey, String traceId, long draftId) {
        ObjectNode body = mapper.createObjectNode();
        body.put("source", "AI_SPLIT");
        body.put("aiTraceId", traceId);
        body.put("draftId", draftId);
        body.set("subtasks", subtasks);
        return commit(token, "POST", "/api/v1/tasks/" + parentId + "/subtasks:batch", body, idempotencyKey, traceId);
    }

    @Override
    public CommitResult saveDailyDraft(DelegationToken token, LocalDate date, JsonNode content, String idempotencyKey, String traceId, long draftId) {
        ObjectNode body = mapper.createObjectNode();
        body.put("source", "AI_DRAFT");
        body.put("aiDraftId", draftId);
        body.put("aiTraceId", traceId);
        body.set("content", content);
        return commit(token, "PUT", "/api/v1/reports/" + date + "/draft", body, idempotencyKey, traceId);
    }

    @Override
    public CommitResult closeTasks(DelegationToken token, List<Long> ids, String idempotencyKey, String traceId) {
        ObjectNode body = mapper.createObjectNode();
        body.put("close_reason", "CANCELLED");
        body.put("aiTraceId", traceId);
        var array = body.putArray("ids");
        ids.forEach(array::add);
        return commit(token, "POST", "/api/v1/tasks:batch-close", body, idempotencyKey, traceId);
    }

    private JsonNode send(DelegationToken token, String method, String path, String json, String idempotencyKey) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(trim(properties.getBusiness().getBaseUrl()) + path))
                    .timeout(properties.getTimeout().getTool())
                    .header("Authorization", "Bearer " + token.raw())
                    .header("X-Trace-Id", token.traceId());
            if (json == null) {
                builder.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                builder.header("Content-Type", "application/json");
                if (idempotencyKey != null) {
                    builder.header("Idempotency-Key", idempotencyKey);
                }
                builder.method(method, HttpRequest.BodyPublishers.ofString(json));
            }
            HttpRequest request = builder.build();
            HttpResponse<String> response = breaker.executeSupplier(() -> {
                try {
                    HttpResponse<String> raw = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    if (raw.statusCode() >= 500) {
                        throw new java.io.IOException("status " + raw.statusCode());
                    }
                    return raw;
                } catch (AiException ex) {
                    throw ex;
                } catch (Exception ex) {
                    throw new IllegalStateException(ex);
                }
            });
            if (response.statusCode() == 404) {
                return null;
            }
            if (response.statusCode() == 403) {
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, "你没有查看该范围数据的权限");
            }
            if (response.statusCode() >= 400) {
                throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "业务服务暂时不可用");
            }
            if (response.body() == null || response.body().isBlank()) {
                return mapper.createObjectNode();
            }
            return mapper.readTree(response.body());
        } catch (AiException ex) {
            throw ex;
        } catch (CallNotPermittedException ex) {
            throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "业务服务暂时不可用");
        } catch (Exception ex) {
            throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "业务服务暂时不可用");
        }
    }

    private CommitResult commit(DelegationToken token, String method, String path, JsonNode body, String idempotencyKey, String traceId) {
        try {
            JsonNode node = send(token, method, path, mapper.writeValueAsString(body), idempotencyKey);
            if (node == null) {
                return new CommitResult(false, List.of(), "业务服务拒绝了这次写入");
            }
            List<Long> ids = new ArrayList<>();
            node.path("ids").forEach(item -> ids.add(item.asLong()));
            boolean ok = !node.has("ok") || node.path("ok").asBoolean(true);
            return new CommitResult(ok && !ids.isEmpty() || ok, ids, node.path("message").asText(null));
        } catch (AiException ex) {
            return new CommitResult(false, List.of(), ex.getMessage());
        } catch (Exception ex) {
            return new CommitResult(false, List.of(), "业务服务暂时不可用");
        }
    }

    private static String trim(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
