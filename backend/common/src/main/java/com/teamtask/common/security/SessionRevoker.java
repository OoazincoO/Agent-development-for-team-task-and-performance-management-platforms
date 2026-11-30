package com.teamtask.common.security;

import java.time.Instant;

public interface SessionRevoker {

    void revokeUser(long tenantId, long userId);

    void revokeFamily(String familyId);

    void revokeAccessToken(String jti, Instant expiresAt);
}
