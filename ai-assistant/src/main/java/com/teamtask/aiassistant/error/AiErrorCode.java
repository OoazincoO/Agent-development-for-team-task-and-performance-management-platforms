package com.teamtask.aiassistant.error;

public enum AiErrorCode {
    BAD_REQUEST(400),
    INPUT_TOO_SHORT(400),
    IDENTITY_MISMATCH(400),
    UNAUTHORIZED(401),
    TOKEN_REVOKED(401),
    FORBIDDEN_SCOPE(403),
    PERSONAL_ACCESS_REQUIRED(403),
    NOT_FOUND(404),
    TASK_NOT_FOUND(404),
    DRAFT_CONFLICT(409),
    COMMIT_FAILED(422),
    DRAFT_EXPIRED(422),
    UNDO_NOT_ALLOWED(422),
    SCHEMA_INVALID(422),
    REFERENCE_OUT_OF_SCOPE(422),
    AUDIT_FAILED(500),
    UNGROUNDED_NUMBER(422),
    SAMPLE_SUPPRESSED(422),
    UPSTREAM_UNAVAILABLE(503),
    TIMEOUT_IDLE(504),
    TIMEOUT_TOTAL(504);

    private final int httpStatus;

    AiErrorCode(int httpStatus) {
        this.httpStatus = httpStatus;
    }

    public int httpStatus() {
        return httpStatus;
    }
}
