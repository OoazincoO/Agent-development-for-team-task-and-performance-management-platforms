package com.teamtask.common.error;

import java.util.List;

public class ApiException extends RuntimeException {

    private final int status;
    private final String code;
    private final List<ErrorDetail> details;

    public ApiException(int status, String code, String message, List<ErrorDetail> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? List.of() : List.copyOf(details);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public List<ErrorDetail> details() {
        return details;
    }

    public static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message, List.of());
    }

    public static ApiException badRequest(String code, String message, List<ErrorDetail> details) {
        return new ApiException(400, code, message, details);
    }

    public static ApiException unauthorized(String code, String message) {
        return new ApiException(401, code, message, List.of());
    }

    public static ApiException forbidden(String message) {
        return new ApiException(403, ErrorCode.FORBIDDEN, message, List.of());
    }

    public static ApiException forbidden(String code, String message) {
        return new ApiException(403, code, message, List.of());
    }

    public static ApiException notFound(String message) {
        return new ApiException(404, ErrorCode.NOT_FOUND, message, List.of());
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message, List.of());
    }

    public static ApiException unprocessable(String message) {
        return new ApiException(422, ErrorCode.BUSINESS_RULE, message, List.of());
    }

    public static ApiException tooMany(String message) {
        return new ApiException(429, ErrorCode.RATE_LIMITED, message, List.of());
    }
}
