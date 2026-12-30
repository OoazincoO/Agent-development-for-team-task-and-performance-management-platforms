package com.teamtask.common.error;

public final class ErrorCode {

    public static final String VALIDATION_ERROR = "VALIDATION_ERROR";
    public static final String IDENTITY_MISMATCH = "IDENTITY_MISMATCH";
    public static final String INVALID_CREDENTIALS = "INVALID_CREDENTIALS";
    public static final String ACCOUNT_LOCKED = "ACCOUNT_LOCKED";
    public static final String ACCOUNT_DISABLED = "ACCOUNT_DISABLED";
    public static final String CAPTCHA_REQUIRED = "CAPTCHA_REQUIRED";
    public static final String CAPTCHA_INVALID = "CAPTCHA_INVALID";
    public static final String TOTP_REQUIRED = "TOTP_REQUIRED";
    public static final String TOTP_INVALID = "TOTP_INVALID";
    public static final String TOTP_REUSED = "TOTP_REUSED";
    public static final String UNAUTHORIZED = "UNAUTHORIZED";
    public static final String TOKEN_REVOKED = "TOKEN_REVOKED";
    public static final String REFRESH_REUSED = "REFRESH_REUSED";
    public static final String CSRF_REJECTED = "CSRF_REJECTED";
    public static final String FORBIDDEN = "FORBIDDEN";
    public static final String FORBIDDEN_SCOPE = "FORBIDDEN_SCOPE";
    public static final String NOT_FOUND = "NOT_FOUND";
    public static final String CONFLICT = "CONFLICT";
    public static final String BUSINESS_RULE = "BUSINESS_RULE";
    public static final String RATE_LIMITED = "RATE_LIMITED";
    public static final String IDEMPOTENCY_KEY_REQUIRED = "IDEMPOTENCY_KEY_REQUIRED";
    public static final String IDEMPOTENCY_IN_PROGRESS = "IDEMPOTENCY_IN_PROGRESS";
    public static final String TENANT_CONTEXT_MISSING = "TENANT_CONTEXT_MISSING";
    public static final String INTERNAL = "INTERNAL";

    private ErrorCode() {
    }
}
