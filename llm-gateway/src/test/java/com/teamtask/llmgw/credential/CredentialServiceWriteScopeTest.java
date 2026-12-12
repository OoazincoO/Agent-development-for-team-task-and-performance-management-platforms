package com.teamtask.llmgw.credential;

import com.teamtask.llmgw.web.GatewayException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.PlatformTransactionManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class CredentialServiceWriteScopeTest {

    @Test
    void saveRejectsTenantScopeBeforeWriting() {
        ModelCredentialRepository repository = new InMemoryModelCredentialRepository();
        @SuppressWarnings("unchecked")
        ObjectProvider<PlatformTransactionManager> transactions = mock(ObjectProvider.class);
        CredentialService service = new CredentialService(
                repository, null, null, null, null, null, null, transactions, new InMemoryCredentialAudit());

        assertThatThrownBy(() -> service.save(2L, "https://api.deepseek.com", "sk-test-not-a-real-key-abcd", 1L, 1L))
                .isInstanceOf(GatewayException.class)
                .satisfies(error -> {
                    GatewayException gateway = (GatewayException) error;
                    assertThat(gateway.getHttpStatus()).isBetween(400, 499);
                    assertThat(gateway.getCode()).isEqualTo("CREDENTIAL_SCOPE_NOT_ALLOWED");
                });
        assertThat(repository.findActive(2L)).isEmpty();
        assertThat(repository.findPlatformDefault()).isEmpty();
    }
}
