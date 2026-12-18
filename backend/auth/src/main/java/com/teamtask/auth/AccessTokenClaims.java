package com.teamtask.auth;

import java.time.Instant;

public record AccessTokenClaims(
        long userId,
        long tenantId,
        long deptId,
        int scopeVer,
        String jti,
        Instant expiresAt
) {
}
