package com.teamtask.llmgw.provider;

public final class UpstreamCallException extends RuntimeException {

    private final Integer status;

    private UpstreamCallException(Integer status, String message) {
        super(message);
        this.status = status;
    }

    public static UpstreamCallException fromStatus(int status) {
        return new UpstreamCallException(status, "upstream HTTP " + status);
    }

    public static UpstreamCallException io() {
        return new UpstreamCallException(null, "upstream io failure");
    }

    public Integer status() {
        return status;
    }

    public boolean retryable() {
        if (status != null && status >= 300 && status < 400) {
            return false;
        }
        return status == null || status == 429 || status == 500 || status == 503;
    }

    public String degradeReason() {
        if (status == null) {
            return null;
        }
        return switch (status) {
            case 401 -> "UPSTREAM_AUTH";
            case 402 -> "UPSTREAM_BALANCE";
            default -> null;
        };
    }

    public String errorCode() {
        if (status == null) {
            return "ALL_UPSTREAM_FAILED";
        }
        return switch (status) {
            case 401 -> "UPSTREAM_AUTH_FAILED";
            case 402 -> "UPSTREAM_BALANCE_INSUFFICIENT";
            case 400, 422 -> "UPSTREAM_BAD_REQUEST";
            default -> "ALL_UPSTREAM_FAILED";
        };
    }

    public int httpStatus() {
        if (status == null) {
            return 502;
        }
        return switch (status) {
            case 401, 402 -> 503;
            case 400, 422 -> 422;
            default -> 502;
        };
    }
}