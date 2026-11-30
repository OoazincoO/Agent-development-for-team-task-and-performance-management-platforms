package com.teamtask.aiassistant.error;

import java.util.LinkedHashMap;
import java.util.Map;

public class AiException extends RuntimeException {

    private final AiErrorCode code;

    public AiException(AiErrorCode code, String message) {
        super(message);
        this.code = code;
    }

    public AiErrorCode code() {
        return code;
    }

    public Map<String, Object> body(String traceId) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("code", code.name());
        body.put("message", getMessage());
        body.put("traceId", traceId);
        body.put("details", Map.of());
        return body;
    }
}
