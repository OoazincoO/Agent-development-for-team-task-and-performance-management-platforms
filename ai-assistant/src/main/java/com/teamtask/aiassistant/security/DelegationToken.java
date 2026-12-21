package com.teamtask.aiassistant.security;

import java.time.Instant;
import java.util.Set;

public record DelegationToken(
        long tenantId,
        long userId,
        String traceId,
        Set<String> scopes,
        Instant expiresAt,
        String raw
) {
}
