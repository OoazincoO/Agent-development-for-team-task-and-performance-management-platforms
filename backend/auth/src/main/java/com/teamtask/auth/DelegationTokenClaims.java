package com.teamtask.auth;

import java.time.Instant;
import java.util.Set;

public record DelegationTokenClaims(
        long userId,
        long tenantId,
        long deptId,
        int scopeVer,
        String jti,
        Instant expiresAt,
        String actor,
        String traceId,
        Set<String> scopes
) {

    public DelegationTokenClaims {
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
    }
}
