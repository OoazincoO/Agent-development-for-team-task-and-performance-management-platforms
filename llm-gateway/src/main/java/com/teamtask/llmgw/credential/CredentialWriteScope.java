package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.web.GatewayException;

public final class CredentialWriteScope {

    private CredentialWriteScope() {
    }

    public static void requirePlatformDefault(Long tenantId, String scope) {
        if (tenantId != null || !platformScope(scope)) {
            throw new GatewayException(400, "CREDENTIAL_SCOPE_NOT_ALLOWED", "只能写入平台默认 Key");
        }
    }

    private static boolean platformScope(String scope) {
        if (scope == null || scope.isBlank()) {
            return true;
        }
        return "platform".equalsIgnoreCase(scope) || "platform_default".equalsIgnoreCase(scope);
    }
}
