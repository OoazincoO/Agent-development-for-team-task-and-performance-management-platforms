package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.web.GatewayException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CredentialWriteScopeTest {

    @Test
    void allowsOnlyThePlatformDefaultScope() {
        assertThatCode(() -> CredentialWriteScope.requirePlatformDefault(null, null)).doesNotThrowAnyException();
        assertThatCode(() -> CredentialWriteScope.requirePlatformDefault(null, "  ")).doesNotThrowAnyException();
        assertThatCode(() -> CredentialWriteScope.requirePlatformDefault(null, "platform")).doesNotThrowAnyException();
        assertThatCode(() -> CredentialWriteScope.requirePlatformDefault(null, "PLATFORM_DEFAULT")).doesNotThrowAnyException();
    }

    @Test
    void rejectsTenantAndOtherScopes() {
        assertRejected(2L, null);
        assertRejected(0L, "platform");
        assertRejected(null, "tenant");
        assertRejected(null, "tenant:9");
        assertRejected(null, "*");
    }

    private static void assertRejected(Long tenantId, String scope) {
        assertThatThrownBy(() -> CredentialWriteScope.requirePlatformDefault(tenantId, scope))
                .isInstanceOf(GatewayException.class)
                .satisfies(error -> {
                    GatewayException gateway = (GatewayException) error;
                    assertThat(gateway.getHttpStatus()).isBetween(400, 499);
                    assertThat(gateway.getCode()).isEqualTo("CREDENTIAL_SCOPE_NOT_ALLOWED");
                });
    }
}