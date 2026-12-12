package com.teamtask.llmgw.credential;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.Types;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 调用 {@code audit.append_audit_log}。函数要求 {@code p_tenant_id} 与
 * {@code current_setting('app.tenant_id')} 一致，所以先 set_config。
 * detail 只放 key_last4，不放明文、密文或指纹。
 */
@Component
@Profile("postgres")
public class JdbcCredentialAudit implements CredentialAudit {

    static final String APPEND_SQL = """
            SELECT audit.append_audit_log(
                ?, ?, ?, ?, ?, 'llm-gateway', 'model_credential', ?, CAST(? AS jsonb),
                NULL, ?, ?, NULL, NULL, NULL)
            """;

    private final JdbcTemplate jdbc;

    public JdbcCredentialAudit(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(CredentialAuditEvent event) {
        jdbc.execute((java.sql.Connection connection) -> {
            try (PreparedStatement setTenant = connection.prepareStatement(
                    "SELECT set_config('app.tenant_id', ?, true)")) {
                setTenant.setString(1, Long.toString(event.tenantId()));
                setTenant.execute();
            }
            try (PreparedStatement append = connection.prepareStatement(APPEND_SQL)) {
                int index = 1;
                append.setLong(index++, event.tenantId());
                append.setLong(index++, newId());
                append.setString(index++, event.action());
                append.setString(index++, event.result());
                append.setLong(index++, event.actorUserId());
                if (event.credentialId() == null) {
                    append.setNull(index++, Types.VARCHAR);
                } else {
                    append.setString(index++, Long.toString(event.credentialId()));
                }
                append.setString(index++, event.detailJson());
                if (event.traceId() == null) {
                    append.setNull(index++, Types.VARCHAR);
                } else {
                    append.setString(index++, event.traceId());
                }
                if (event.requestId() == null) {
                    append.setNull(index++, Types.VARCHAR);
                } else {
                    append.setString(index, event.requestId());
                }
                append.execute();
            }
            return null;
        });
    }

    private static long newId() {
        return System.currentTimeMillis() * 1000 + ThreadLocalRandom.current().nextInt(1000);
    }
}