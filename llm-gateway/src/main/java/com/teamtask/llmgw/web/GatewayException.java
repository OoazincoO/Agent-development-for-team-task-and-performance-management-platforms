package com.teamtask.llmgw.web;

import java.util.Map;

public class GatewayException extends RuntimeException {

    private final int httpStatus;
    private final String code;
    private final String degradeReason;
    private final Map<String, Object> details;

    public GatewayException(int httpStatus, String code, String message) {
        this(httpStatus, code, message, null, Map.of());
    }

    public GatewayException(int httpStatus, String code, String message, String degradeReason, Map<String, Object> details) {
        super(message);
        this.httpStatus = httpStatus;
        this.code = code;
        this.degradeReason = degradeReason;
        this.details = details == null ? Map.of() : Map.copyOf(details);
    }

    public int getHttpStatus() {
        return httpStatus;
    }

    public String getCode() {
        return code;
    }

    public String getDegradeReason() {
        return degradeReason;
    }

    public Map<String, Object> getDetails() {
        return details;
    }
}
