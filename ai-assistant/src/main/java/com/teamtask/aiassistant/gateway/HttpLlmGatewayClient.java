package com.teamtask.aiassistant.gateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.security.DelegationToken;
import com.teamtask.aiassistant.support.Hashes;
import com.teamtask.aiassistant.gateway.GatewayTypes.GatewayCompletion;
import com.teamtask.aiassistant.gateway.GatewayTypes.ModelRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.RepairRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.StreamListener;
import com.teamtask.aiassistant.gateway.GatewayTypes.Violation;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ai.gateway.mode", havingValue = "http")
public class HttpLlmGatewayClient implements LlmGatewayClient {

    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final HttpClient http;
    private final CircuitBreaker breaker;

    public HttpLlmGatewayClient(AiProperties properties, ObjectMapper mapper) {
        this.properties = properties;
        this.mapper = mapper;
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        this.breaker = CircuitBreaker.of("llm-gateway", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.TIME_BASED)
                .slidingWindowSize(10)
                .minimumNumberOfCalls(4)
                .failureRateThreshold(50)
                .waitDurationInOpenState(Duration.ofSeconds(30))
                .permittedNumberOfCallsInHalfOpenState(3)
                .build());
    }

    @Override
    public GatewayCompletion stream(ModelRequest request, StreamListener listener) {
        ObjectNode body = mapper.createObjectNode();
        body.put("model", LogicalModels.FEATURE_DEFAULT);
        body.put("stream", true);
        body.put("temperature", request.temperature());
        body.put("max_tokens", request.maxTokens());
        body.putObject("response_format").put("type", "json_object");
        ArrayNode messages = body.putArray("messages");
        messages.addObject().put("role", "system").put("content", request.system());
        messages.addObject().put("role", "user").put("content", request.user());
        ObjectNode metadata = body.putObject("metadata");
        metadata.put("schema_id", request.schemaId());
        metadata.put("logical_model", request.logicalModel());
        metadata.put("untrusted_blocks", request.untrustedBlocks());
        metadata.put("pseudonymized", true);
        metadata.putArray("allow_tools");
        if (request.bizTaskId() != null) {
            metadata.put("biz_task_id", request.bizTaskId());
        }
        try {
            HttpRequest httpRequest = base(request.token(), request.feature(), request.promptVersion(), request.traceId())
                    .uri(URI.create(trim(properties.getGateway().getBaseUrl()) + "/v1/chat/completions"))
                    .timeout(Duration.ofSeconds(35))
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<InputStream> response = breaker.executeSupplier(() -> send(httpRequest));
            if (response.statusCode() >= 500) {
                return rule(request, "MODEL_UNAVAILABLE");
            }
            if (response.statusCode() == 429) {
                return rule(request, "QUOTA_100");
            }
            if (response.statusCode() == 422) {
                throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
            }
            if (response.statusCode() >= 400) {
                throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "模型网关拒绝了这次请求");
            }
            return readStream(response, listener, request.cancel());
        } catch (AiException ex) {
            throw ex;
        } catch (io.github.resilience4j.circuitbreaker.CallNotPermittedException ex) {
            return rule(request, "MODEL_UNAVAILABLE");
        } catch (Exception ex) {
            return rule(request, "MODEL_UNAVAILABLE");
        }
    }

    @Override
    public GatewayCompletion repair(RepairRequest request) {
        ObjectNode body = mapper.createObjectNode();
        body.put("gateway_request_id", request.gatewayRequestId());
        body.put("trace_id", request.traceId());
        body.put("feature", request.feature());
        ArrayNode violations = body.putArray("violations");
        List<Violation> limited = request.violations().size() > 5
                ? request.violations().subList(0, 5) : request.violations();
        for (Violation violation : limited) {
            violations.addObject().put("code", violation.code()).put("path", violation.path());
        }
        try {
            HttpRequest httpRequest = base(request.token(), request.feature(), request.promptVersion(), request.traceId())
                    .uri(URI.create(trim(properties.getGateway().getBaseUrl()) + "/v1/chat/completions/repair"))
                    .timeout(request.callTimeout() == null ? Duration.ofSeconds(20) : request.callTimeout())
                    .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body)))
                    .build();
            HttpResponse<String> response = http.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() == 422) {
                JsonNode node = mapper.readTree(response.body());
                String code = node.path("code").asText("");
                if ("REPAIR_EXHAUSTED".equals(code) || "SCHEMA_INVALID".equals(code)) {
                    throw new AiException(AiErrorCode.SCHEMA_INVALID, "修复次数已用完，请手动处理");
                }
                throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
            }
            if (response.statusCode() >= 400) {
                throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
            }
            JsonNode node = mapper.readTree(response.body());
            String content = node.has("content")
                    ? (node.get("content").isTextual() ? node.get("content").asText() : node.get("content").toString())
                    : node.path("choices").path(0).path("message").path("content").asText("");
            int repairs = node.path("repair_retries").asInt(1);
            String kind = node.path("repair_kind").asText("BUSINESS_RULE");
            String requestId = header(response, "X-Gateway-Request-Id", request.gatewayRequestId());
            return new GatewayCompletion(content, true, Math.min(repairs, 1), kind, null, "NONE",
                    LogicalModels.fromGatewayHeader(header(response, "X-Model-Final", "chat")),
                    parseInt(header(response, "X-Config-Version", "0")), requestId,
                    0, 0, 0, decimal(header(response, "X-Cost-Cny", "0")),
                    false, false, null, false);
        } catch (AiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new AiException(AiErrorCode.SCHEMA_INVALID, "生成结果未通过校验，请手动处理");
        }
    }

    private GatewayCompletion readStream(HttpResponse<InputStream> response, StreamListener listener, java.util.concurrent.atomic.AtomicBoolean cancel)
            throws Exception {
        String logical = LogicalModels.fromGatewayHeader(header(response, "X-Model-Final", "chat"));
        String tier = header(response, "X-Degrade-Tier", "NONE");
        String reason = blankToNull(header(response, "X-Degrade-Reason", ""));
        int config = parseInt(header(response, "X-Config-Version", "0"));
        String requestId = header(response, "X-Gateway-Request-Id", "");
        boolean cacheHit = Boolean.parseBoolean(header(response, "X-Cache-Hit", "false"));
        BigDecimal cost = decimal(header(response, "X-Cost-Cny", "0"));
        boolean replay = "REPLAY".equalsIgnoreCase(header(response, "X-Call-Mode", "LIVE"));
        if ("RULE_TEMPLATE".equals(tier) || LogicalModels.RULE.equals(logical)) {
            return new GatewayCompletion("", true, 0, null,
                    reason == null ? "MODEL_UNAVAILABLE" : reason, "RULE_TEMPLATE", LogicalModels.RULE,
                    config, requestId, 0, 0, 0, BigDecimal.ZERO, false, false, null, replay);
        }
        StringBuilder content = new StringBuilder();
        boolean repairing = false;
        int repairs = 0;
        String repairKind = null;
        boolean schemaValid = true;
        int hit = 0;
        int miss = 0;
        int output = 0;
        long start = System.nanoTime();
        Integer ttft = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String event = "message";
            StringBuilder data = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                if (cancel.get()) {
                    break;
                }
                if (line.isEmpty()) {
                    if (data.length() > 0) {
                        String payload = data.toString();
                        if ("gateway".equals(event)) {
                            JsonNode meta = mapper.readTree(payload);
                            if (meta.path("repairing").asBoolean(false)) {
                                repairing = true;
                                content.setLength(0);
                                listener.onRepairing();
                            }
                            if (meta.has("repair_retries")) {
                                repairs = meta.path("repair_retries").asInt();
                            }
                            if (meta.has("repair_kind")) {
                                repairKind = meta.path("repair_kind").asText();
                            }
                            if (meta.has("schema_valid")) {
                                schemaValid = meta.path("schema_valid").asBoolean();
                            }
                            if (meta.has("degrade_tier")) {
                                tier = meta.path("degrade_tier").asText(tier);
                            }
                            if (meta.has("degrade_reason")) {
                                reason = blankToNull(meta.path("degrade_reason").asText());
                            }
                            JsonNode usage = meta.path("usage");
                            hit = usage.path("prompt_cache_hit_tokens").asInt(hit);
                            miss = usage.path("prompt_cache_miss_tokens").asInt(miss);
                            output = usage.path("completion_tokens").asInt(output);
                            if (meta.has("content")) {
                                content.setLength(0);
                                content.append(meta.get("content").isTextual() ? meta.get("content").asText() : meta.get("content").toString());
                            }
                        } else if (!"[DONE]".equals(payload)) {
                            JsonNode chunk = mapper.readTree(payload);
                            String delta = chunk.path("choices").path(0).path("delta").path("content").asText("");
                            if (!delta.isEmpty()) {
                                if (ttft == null) {
                                    ttft = (int) ((System.nanoTime() - start) / 1_000_000L);
                                }
                                content.append(delta);
                                listener.onDelta(delta);
                            }
                        }
                    }
                    data.setLength(0);
                    event = "message";
                    continue;
                }
                if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                } else if (line.startsWith("data:")) {
                    if (data.length() > 0) {
                        data.append('\n');
                    }
                    data.append(line.substring(5).trim());
                }
            }
        }
        if ("RULE_TEMPLATE".equals(tier)) {
            logical = LogicalModels.RULE;
            if (reason == null) {
                reason = "MODEL_UNAVAILABLE";
            }
        }
        return new GatewayCompletion(content.toString(), schemaValid, Math.min(Math.max(repairs, 0), 1), repairKind,
                reason, tier, logical, config, requestId, hit, miss, output, cost, cacheHit, repairing, ttft, replay);
    }

    private HttpResponse<InputStream> send(HttpRequest request) {
        try {
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() >= 500) {
                response.body().close();
                throw new java.io.IOException("gateway " + response.statusCode());
            }
            return response;
        } catch (AiException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private HttpRequest.Builder base(DelegationToken token, String feature, String promptVersion, String traceId) {
        String scopes = String.join(",", token.scopes());
        return HttpRequest.newBuilder()
                .header("Authorization", "Bearer " + token.raw())
                .header("Content-Type", "application/json")
                .header("X-AI-Feature", feature)
                .header("X-Prompt-Version", promptVersion)
                .header("traceparent", "00-" + traceId + "-0000000000000001-01")
                .header("X-User-Action", "GENERATE")
                .header("X-Priority", "interactive")
                .header("X-Sensitivity", "NORMAL")
                .header("X-Data-Scope-Hash", Hashes.sha256(token.tenantId() + ":" + token.userId() + ":" + scopes));
    }

    private static GatewayCompletion rule(ModelRequest request, String reason) {
        return new GatewayCompletion("", true, 0, null, reason, "RULE_TEMPLATE", LogicalModels.RULE,
                0, "", 0, 0, 0, BigDecimal.ZERO, false, false, null, false);
    }

    private static String header(HttpResponse<?> response, String name, String fallback) {
        return response.headers().firstValue(name).orElse(fallback);
    }

    private static int parseInt(String raw) {
        try {
            return Integer.parseInt(raw.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static BigDecimal decimal(String raw) {
        try {
            return new BigDecimal(raw.trim());
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String trim(String url) {
        if (url.endsWith("/")) {
            return url.substring(0, url.length() - 1);
        }
        return url;
    }
}
