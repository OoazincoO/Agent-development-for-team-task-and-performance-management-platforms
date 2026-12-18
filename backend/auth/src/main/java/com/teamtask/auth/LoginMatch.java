package com.teamtask.auth;

public record LoginMatch(
        long tenantId,
        long userId,
        String passwordHash,
        int status,
        boolean totpEnabled,
        byte[] totpSecretEnc
) {
}
