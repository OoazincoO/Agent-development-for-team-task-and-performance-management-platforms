package com.teamtask.llmgw.web;

import com.teamtask.llmgw.config.RuntimeSettings;
import com.teamtask.llmgw.provider.ChatProviderResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ApiExceptionHandler.class);

    private final RuntimeSettings settings;
    private final ChatProviderResolver providers;

    public ApiExceptionHandler(RuntimeSettings settings, ChatProviderResolver providers) {
        this.settings = settings;
        this.providers = providers;
    }

    @ExceptionHandler(GatewayException.class)
    public ResponseEntity<Map<String, Object>> gateway(GatewayException ex, HttpServletRequest request) {
        return ResponseEntity.status(ex.getHttpStatus()).headers(headers -> apply(headers, request, ex.getDegradeReason()))
                .body(body(ex.getCode(), ex.getMessage(), trace(request), ex.getDetails()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> unexpected(Exception ex, HttpServletRequest request) {
        log.error("unhandled gateway error type={}", ex.getClass().getName());
        return ResponseEntity.internalServerError().body(body("INTERNAL", "网关内部错误", trace(request), Map.of()));
    }

    private void apply(org.springframework.http.HttpHeaders headers, HttpServletRequest request, String degradeReason) {
        headers.set("X-Config-Version", String.valueOf(settings.version()));
        headers.set("X-Call-Mode", providers.usageCallMode());
        Object requestId = request.getAttribute(CallerResolver.REQUEST_ID);
        if (requestId != null) {
            headers.set("X-Gateway-Request-Id", requestId.toString());
        }
        if (degradeReason != null) {
            headers.set("X-Degraded", "true");
            headers.set("X-Degrade-Reason", degradeReason);
            headers.set("X-Degrade-Tier", tier(degradeReason));
            headers.set("X-Model-Final", "RULE_TEMPLATE");
        }
    }

    private static String tier(String reason) {
        if ("FAST_MODEL".equals(reason) || "BACKUP_MODEL".equals(reason)) {
            return reason;
        }
        return "RULE_TEMPLATE";
    }

    private static Map<String, Object> body(String code, String message, String traceId, Map<String, Object> details) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code);
        body.put("message", message);
        body.put("traceId", traceId);
        body.put("details", details == null ? Map.of() : details);
        return body;
    }

    private static String trace(HttpServletRequest request) {
        String header = request.getHeader("traceparent");
        if (header == null) {
            return null;
        }
        String[] parts = header.split("-");
        return parts.length >= 2 ? parts[1] : null;
    }
}