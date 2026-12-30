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
        return send(token, "GET", "/api/v1/tasks/" + taskId, null, null, false);
    }

    @Override
    public JsonNode searchTasks(DelegationToken token, JsonNode args, String scenario) {
        StringBuilder path = new StringBuilder("/api/v1/tasks?page=1&size=50");
        if (args != null && args.has("status") && !args.path("status").asText("").isBlank()) {
            path.append("&status=").append(args.path("status").asText());
        }
        JsonNode body = send(token, "GET", path.toString(), null, null, false);
        if (body == null) {
            ObjectNode empty = mapper.createObjectNode();
            empty.putArray("items");
            empty.put("total", 0);
            return empty;
        }
        if (body.isArray()) {
            ObjectNode wrapped = mapper.createObjectNode();
            wrapped.set("items", body);
            wrapped.put("total", body.size());
            return wrapped;
        }
        if (!body.has("items")) {
            ObjectNode wrapped = mapper.createObjectNode();
            wrapped.putArray("items");
            wrapped.put("total", 0);
            return wrapped;
        }
        return body;
    }

    @Override
    public JsonNode dayActivity(DelegationToken token, LocalDate date, String scenario) {
        JsonNode body = send(token, "GET", "/api/v1/me/day-activity?date=" + date, null, null, false);
        if (body == null) {
            throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "当日活动接口尚未就绪或当前用户不可见");
        }
        return body;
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

    private JsonNode send(DelegationToken token, String method, String path, String json, String idempotencyKey, boolean write) {
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(trim(properties.getBusiness().getBaseUrl()) + path))
                    .timeout(properties.getTimeout().getTool())
                    .header("Authorization", "Bearer " + token.raw())
                    .header("Accept", "application/json")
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
            JsonNode payload = parse(response.body());
            if (response.statusCode() == 404) {
                if (write) {
                    throw new AiException(AiErrorCode.COMMIT_FAILED, messageOf(payload, "业务接口不存在或当前用户不可见"));
                }
                return null;
            }
            if (response.statusCode() == 403) {
                String code = payload.path("code").asText("");
                if ("PERSONAL_ACCESS_REQUIRED".equals(code)) {
                    throw new AiException(AiErrorCode.PERSONAL_ACCESS_REQUIRED, messageOf(payload, "查看个人明细需要先提交查看申请"));
                }
                throw new AiException(AiErrorCode.FORBIDDEN_SCOPE, messageOf(payload, "你没有查看该范围数据的权限"));
            }
            if (response.statusCode() == 401) {
                throw new AiException(AiErrorCode.UNAUTHORIZED, messageOf(payload, "委托令牌无效"));
            }
            if (response.statusCode() >= 400) {
                throw new AiException(write ? AiErrorCode.COMMIT_FAILED : AiErrorCode.UPSTREAM_UNAVAILABLE,
                        messageOf(payload, write ? "业务系统拒绝了这次写入" : "业务服务暂时不可用"));
            }
            if (payload == null || payload.isMissingNode() || payload.isNull()) {
                return mapper.createObjectNode();
            }
            return payload;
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
            JsonNode node = send(token, method, path, mapper.writeValueAsString(body), idempotencyKey, true);
            if (node == null) {
                return new CommitResult(false, List.of(), "业务服务拒绝了这次写入");
            }
            List<Long> ids = new ArrayList<>();
            if (node.path("ids").isArray()) {
                node.path("ids").forEach(item -> ids.add(item.asLong()));
            } else if (node.hasNonNull("id")) {
                ids.add(node.get("id").asLong());
            }
            boolean ok = !node.has("ok") || node.path("ok").asBoolean(true);
            return new CommitResult(ok, ids, node.path("message").asText(null));
        } catch (AiException ex) {
            return new CommitResult(false, List.of(), ex.getMessage());
        } catch (Exception ex) {
            return new CommitResult(false, List.of(), "业务服务暂时不可用");
        }
    }

    private JsonNode parse(String body) {
        if (body == null || body.isBlank()) {
            return mapper.createObjectNode();
        }
        try {
            return mapper.readTree(body);
        } catch (Exception ex) {
            return mapper.createObjectNode();
        }
    }

    private static String messageOf(JsonNode payload, String fallback) {
        if (payload != null && payload.hasNonNull("message") && !payload.get("message").asText("").isBlank()) {
            return payload.get("message").asText();
        }
        return fallback;
    }

    private static String trim(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
