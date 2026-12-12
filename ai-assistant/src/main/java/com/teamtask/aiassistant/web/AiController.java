package com.teamtask.aiassistant.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.config.AiProperties;
import com.teamtask.aiassistant.draft.DraftService;
import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.orchestrator.AssistantOrchestrator;
import com.teamtask.aiassistant.security.AuthFilter;
import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.tenant.TenantContext;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/ai/v1")
public class AiController {

    private final AssistantOrchestrator orchestrator;
    private final DraftService drafts;
    private final AiProperties properties;
    private final ObjectMapper mapper;
    private final ExecutorService executor;

    public AiController(AssistantOrchestrator orchestrator, DraftService drafts, AiProperties properties,
                        ObjectMapper mapper, ExecutorService executor) {
        this.orchestrator = orchestrator;
        this.drafts = drafts;
        this.properties = properties;
        this.mapper = mapper;
        this.executor = executor;
    }

    @PostMapping(value = "/split", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> split(@RequestBody SplitRequest request, HttpServletRequest http) {
        if (request.taskId() == null && length(request.title()) + length(request.description()) < 20) {
            throw new AiException(AiErrorCode.INPUT_TOO_SHORT, "任务标题和描述合计至少 20 个字");
        }
        return stream(http, (user, scenario, sse, traceId, subject, requestId) ->
                orchestrator.split(request.taskId(), request.title(), request.description(), user, scenario, sse, traceId, subject, requestId));
    }

    @PostMapping(value = "/daily-report/draft", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> daily(@RequestBody(required = false) DailyRequest request, HttpServletRequest http) {
        DailyRequest body = request == null ? new DailyRequest(null) : request;
        return stream(http, (user, scenario, sse, traceId, subject, requestId) ->
                orchestrator.daily(body.date(), user, scenario, sse, traceId, subject, requestId));
    }

    @GetMapping("/drafts/{id}")
    public Map<String, Object> draft(@PathVariable long id, HttpServletRequest http) {
        return drafts.view(AuthFilter.principal(http), id);
    }

    @PostMapping("/drafts/{id}/confirm")
    public Map<String, Object> confirm(@PathVariable long id, @RequestBody ConfirmRequest request, HttpServletRequest http) {
        if (request.draftVersion() == null) {
            throw new AiException(AiErrorCode.DRAFT_CONFLICT, "缺少 draftVersion");
        }
        return drafts.confirm(AuthFilter.principal(http), id, request.draftVersion(), request.content(),
                AuthFilter.subjectToken(http), AuthFilter.requestId(http));
    }

    @PostMapping("/drafts/{id}/discard")
    public ResponseEntity<Void> discard(@PathVariable long id, HttpServletRequest http) {
        drafts.discard(AuthFilter.principal(http), id, AuthFilter.requestId(http));
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/drafts/{id}/revert")
    public Map<String, Object> revert(@PathVariable long id, HttpServletRequest http) {
        return drafts.revert(AuthFilter.principal(http), id, AuthFilter.subjectToken(http), AuthFilter.requestId(http));
    }

    @GetMapping("/capabilities")
    public Map<String, Object> capabilities() {
        return Map.of(
                "features", java.util.List.of("DECOMPOSE", "DAILY_REPORT"),
                "degraded", false,
                "gatewayMode", properties.getGateway().getMode(),
                "businessMode", properties.getBusiness().getMode()
        );
    }

    private ResponseEntity<SseEmitter> stream(HttpServletRequest http, StreamJob job) {
        UserPrincipal user = AuthFilter.principal(http);
        String traceId = AuthFilter.traceId(http);
        String subject = AuthFilter.subjectToken(http);
        String requestId = AuthFilter.requestId(http);
        String scenario = properties.mockHooksEnabled() ? http.getHeader("X-Mock-Scenario") : null;
        SseEmitter emitter = new SseEmitter(60_000L);
        executor.submit(() -> {
            TenantContext.set(user.tenantId());
            try {
                job.run(user, scenario, new SseWriter(emitter, mapper), traceId, subject, requestId);
            } catch (Exception ex) {
                new SseWriter(emitter, mapper).error(AiErrorCode.UPSTREAM_UNAVAILABLE.name(), "生成失败，请稍后重试", traceId);
            } finally {
                TenantContext.clear();
            }
        });
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM).body(emitter);
    }

    private static int length(String value) {
        return value == null ? 0 : value.length();
    }

    @FunctionalInterface
    private interface StreamJob {
        void run(UserPrincipal user, String scenario, SseWriter sse, String traceId, String subjectToken, String requestId);
    }
}

record SplitRequest(Long taskId, String title, String description) {
}

record DailyRequest(String date) {
}

record ConfirmRequest(Integer draftVersion, JsonNode content) {
}

@RestControllerAdvice
class ApiErrors {

    @ExceptionHandler(AiException.class)
    ResponseEntity<Map<String, Object>> ai(AiException ex, HttpServletRequest request) {
        String traceId = AuthFilter.traceId(request);
        return ResponseEntity.status(ex.code().httpStatus()).body(ex.body(traceId));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> other(Exception ex, HttpServletRequest request) {
        String traceId = AuthFilter.traceId(request);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "服务暂时不可用").body(traceId));
    }
}
