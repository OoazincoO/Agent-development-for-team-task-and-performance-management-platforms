package com.teamtask.llmgw.credential;

public record CredentialAuditEvent(
        String action,
        String result,
        long actorUserId,
        long tenantId,
        String keyLast4,
        Long credentialId,
        String traceId,
        String requestId
) {
    public static final String CREATED = "MODEL_KEY_CREATED";
    public static final String REPLACED = "MODEL_KEY_REPLACED";
    public static final String REVOKED = "MODEL_KEY_REVOKED";
    public static final String VERIFY_FAILED = "MODEL_KEY_VERIFY_FAILED";

    public CredentialAuditEvent {
        if (keyLast4 != null) {
            String trimmed = keyLast4.trim();
            if (trimmed.isEmpty()) {
                keyLast4 = null;
            } else if (trimmed.length() != 4) {
                throw new IllegalArgumentException("audit detail only accepts the last 4 characters of a key");
            } else {
                keyLast4 = trimmed;
            }
        }
    }

    public String detailJson() {
        if (keyLast4 == null) {
            return "{}";
        }
        return "{\"key_last4\":\"" + keyLast4.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}";
    }
}