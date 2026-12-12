package com.teamtask.llmgw.credential;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class JdbcCredentialAuditTest {

    @Test
    void callsAppendAuditLogAndKeepsDetailToLast4() {
        assertThat(JdbcCredentialAudit.APPEND_SQL).contains("audit.append_audit_log");
        assertThat(JdbcCredentialAudit.APPEND_SQL).doesNotContain("INSERT INTO audit.audit_log");
        CredentialAuditEvent event = new CredentialAuditEvent(
                CredentialAuditEvent.CREATED, "SUCCESS", 42L, 1L, "abcd", 9L, null, null);
        assertThat(event.detailJson()).isEqualTo("{\"key_last4\":\"abcd\"}");
        assertThat(event.detailJson()).doesNotContain("sk-");
    }
}