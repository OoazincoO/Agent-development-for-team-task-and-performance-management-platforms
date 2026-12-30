package com.teamtask.llmgw.credential;

import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 以 {@code llmgw_rw} 调用 {@code audit.append_audit_log}。
 * 该角色只有函数执行权限，不能读写 {@code audit.audit_log}。
 * detail 只放 Key 后 4 位。{@code p_id} 由本进程分配，表上没有序列。
 */
@Component
@Profile("postgres")
public class JdbcCredentialAuditSink implements CredentialAuditSink {

    private static final String AGENT_ID = "llm-gateway";
    private static final String RESOURCE_TYPE = "model_credential";

    private final JdbcTemplate jdbc;
    private final AtomicLong ids = new AtomicLong(Instant.now().toEpochMilli() << 20);

    public JdbcCredentialAuditSink(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void append(CredentialAuditEvent event) {
        String requestId = LoggingCredentialAuditSink.correlatedRequestId(event);
        long id = ids.incrementAndGet();
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            boolean restoreAutoCommit = connection.getAutoCommit();
            if (restoreAutoCommit) {
                connection.setAutoCommit(false);
            }
            try {
                try (PreparedStatement tenant = connection.prepareStatement(
                        "SELECT set_config('app.tenant_id', ?, true)")) {
                    tenant.setString(1, Long.toString(event.tenantId()));
                    tenant.execute();
                }
                try (PreparedStatement append = connection.prepareStatement("""
                        SELECT audit.append_audit_log(
                            ?::bigint, ?::bigint, ?, ?, ?::bigint, ?, ?, ?, ?::jsonb,
                            NULL::inet, ?, ?, NULL::bigint, NULL::text, NULL::text)
                        """)) {
                    append.setLong(1, event.tenantId());
                    append.setLong(2, id);
                    append.setString(3, event.action());
                    append.setString(4, event.result());
                    append.setLong(5, event.actorUserId());
                    append.setString(6, AGENT_ID);
                    append.setString(7, RESOURCE_TYPE);
                    if (event.credentialId() == null) {
                        append.setNull(8, Types.VARCHAR);
                    } else {
                        append.setString(8, Long.toString(event.credentialId()));
                    }
                    append.setString(9, event.detailJson());
                    if (event.traceId() == null || event.traceId().isBlank()) {
                        append.setNull(10, Types.VARCHAR);
                    } else {
                        append.setString(10, event.traceId());
                    }
                    if (requestId == null || requestId.isBlank()) {
                        append.setNull(11, Types.VARCHAR);
                    } else {
                        append.setString(11, requestId);
                    }
                    append.execute();
                }
                if (restoreAutoCommit) {
                    connection.commit();
                }
                return null;
            } catch (SQLException | RuntimeException ex) {
                if (restoreAutoCommit) {
                    connection.rollback();
                }
                throw ex;
            } finally {
                if (restoreAutoCommit) {
                    connection.setAutoCommit(true);
                }
            }
        });
    }
}
