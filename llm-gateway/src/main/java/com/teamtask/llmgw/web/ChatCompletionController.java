package com.teamtask.llmgw.web;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.llmgw.chat.ChatCompletionService;
import com.teamtask.llmgw.chat.CompletionOutcome;
import com.teamtask.llmgw.provider.ChatMessage;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@RestController
public class ChatCompletionController {

    private final ChatCompletionService service;
    private final CallerResolver callers;
    private final ObjectMapper json;
    private final ExecutorService sse = Executors.newVirtualThreadPerTaskExecutor();

    public ChatCompletionController(ChatCompletionService service, CallerResolver callers, ObjectMapper json) {
        this.service = service;
        this.callers = callers;
        this.json = json;
    }

    @PostMapping("/v1/chat/completions")
    public Object complete(@RequestBody ChatCompletionBody body, HttpServletRequest request, HttpServletResponse response) {
        String feature = requiredFeature(request);
        Caller caller = callers.resolve(request, feature);
        List<ChatMessage> messages = messages(body.messages());
        boolean stream = Boolean.TRUE.equals(body.stream());
        boolean expectJson = expectsJson(body);
        String schemaId = schemaId(body.metadata());
        CompletionOutcome outcome = service.complete(caller, body.model(), messages, stream, body.temperature(),
                body.maxTokens(), schemaId, expectJson || schemaId != null);
        applyHeaders(response, outcome);
        if (!stream) {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            return ResponseEntity.ok(outcome.body());
        }
        response.setContentType("text/event-stream;charset=UTF-8");
        return stream(outcome);
    }

    @PostMapping("/v1/chat/completions/repair")
    public Object repair(@RequestBody RepairBody body, HttpServletRequest request, HttpServletResponse response) {
        String feature = request.getHeader("X-AI-Feature");
        Caller caller = callers.resolve(request, feature == null ? "DECOMPOSE" : feature);
        List<String> errors = new ArrayList<>();
        if (body.errors() != null) {
            for (RepairError error : body.errors()) {
                errors.add(error.code() + ": " + error.path());
            }
        }
        boolean stream = Boolean.TRUE.equals(body.stream());
        CompletionOutcome outcome = service.repair(caller, body.gatewayRequestId(), body.repairKind(), errors, stream);
        applyHeaders(response, outcome);
        if (!stream) {
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            return ResponseEntity.ok(outcome.body());
        }
        response.setContentType("text/event-stream;charset=UTF-8");
        return stream(outcome);
    }

    private SseEmitter stream(CompletionOutcome outcome) {
        SseEmitter emitter = new SseEmitter(60_000L);
        sse.execute(() -> {
            try {
                if (outcome.streamRepairing()) {
                    emitter.send(SseEmitter.event().data("{\"status\":\"repairing\"}"));
                }
                emitter.send(SseEmitter.event().data(chunk(outcome, Map.of("role", "assistant"), null)));
                for (String piece : pieces(outcome.content())) {
                    emitter.send(SseEmitter.event().data(chunk(outcome, Map.of("content", piece), null)));
                }
                emitter.send(SseEmitter.event().data(chunk(outcome, Map.of(), "stop")));
                emitter.send(SseEmitter.event().name("gateway").data(json.writeValueAsString(tail(outcome))));
                emitter.send(SseEmitter.event().data("[DONE]"));
                emitter.complete();
            } catch (Exception ex) {
                emitter.completeWithError(ex);
            }
        });
        return emitter;
    }

    private String chunk(CompletionOutcome outcome, Map<String, String> delta, String finish) throws Exception {
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("delta", delta);
        choice.put("finish_reason", finish);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "chatcmpl-" + outcome.requestId());
        body.put("object", "chat.completion.chunk");
        body.put("model", outcome.logicalModel());
        body.put("choices", List.of(choice));
        return json.writeValueAsString(body);
    }

    private static Map<String, Object> tail(CompletionOutcome outcome) {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", outcome.cacheHitTokens() + outcome.cacheMissTokens());
        usage.put("completion_tokens", outcome.outputTokens());
        usage.put("prompt_cache_hit_tokens", outcome.cacheHitTokens());
        usage.put("prompt_cache_miss_tokens", outcome.cacheMissTokens());
        Map<String, Object> tail = new LinkedHashMap<>();
        tail.put("usage", usage);
        tail.put("degrade_tier", outcome.degradeTier());
        tail.put("schema_valid", true);
        if (outcome.streamRepairing()) {
            tail.put("status", "repaired");
        }
        return tail;
    }

    private static void applyHeaders(HttpServletResponse response, CompletionOutcome outcome) {
        response.setHeader("X-Gateway-Request-Id", outcome.requestId());
        response.setHeader("X-Model-Final", outcome.modelFinalHeader());
        response.setHeader("X-Degraded", Boolean.toString(outcome.degraded()));
        response.setHeader("X-Degrade-Tier", outcome.degradeTier());
        if (outcome.degradeReason() != null) {
            response.setHeader("X-Degrade-Reason", outcome.degradeReason());
        }
        response.setHeader("X-Call-Mode", outcome.callMode());
        response.setHeader("X-Config-Version", String.valueOf(outcome.configVersion()));
        response.setHeader("X-Cache-Hit", "false");
    }

    private static String requiredFeature(HttpServletRequest request) {
        String feature = request.getHeader("X-AI-Feature");
        if (feature == null || feature.isBlank()) {
            throw new GatewayException(400, "MISSING_FEATURE", "缺少 X-AI-Feature");
        }
        return feature;
    }

    private static List<ChatMessage> messages(List<IncomingMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            throw new GatewayException(400, "MESSAGES_REQUIRED", "messages 不能为空");
        }
        List<ChatMessage> copy = new ArrayList<>();
        for (IncomingMessage message : messages) {
            copy.add(new ChatMessage(message.role(), message.content()));
        }
        return copy;
    }

    private static boolean expectsJson(ChatCompletionBody body) {
        return body.responseFormat() != null && "json_object".equals(body.responseFormat().get("type"));
    }

    private static String schemaId(Map<String, Object> metadata) {
        if (metadata == null || metadata.get("schema_id") == null) {
            return null;
        }
        return String.valueOf(metadata.get("schema_id"));
    }

    static List<String> pieces(String content) {
        List<String> pieces = new ArrayList<>();
        if (content == null || content.isEmpty()) {
            return pieces;
        }
        int index = 0;
        while (index < content.length()) {
            int end = Math.min(content.length(), index + 2);
            if (end < content.length() && Character.isHighSurrogate(content.charAt(end - 1))) {
                end++;
            }
            pieces.add(content.substring(index, end));
            index = end;
        }
        return pieces;
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
record ChatCompletionBody(
        String model,
        List<IncomingMessage> messages,
        Boolean stream,
        Double temperature,
        @JsonProperty("max_tokens") Integer maxTokens,
        @JsonProperty("response_format") Map<String, Object> responseFormat,
        Map<String, Object> metadata
) {
}

@JsonIgnoreProperties(ignoreUnknown = true)
record IncomingMessage(String role, String content) {
}

@JsonIgnoreProperties(ignoreUnknown = true)
record RepairBody(
        @JsonProperty("gateway_request_id") String gatewayRequestId,
        @JsonProperty("repair_kind") String repairKind,
        List<RepairError> errors,
        Boolean stream
) {
}

@JsonIgnoreProperties(ignoreUnknown = true)
record RepairError(String code, String path) {
}