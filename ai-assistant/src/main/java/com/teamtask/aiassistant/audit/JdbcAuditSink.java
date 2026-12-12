package com.teamtask.aiassistant.audit;

import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "ai.audit.sink", havingValue = "jdbc")
public class JdbcAuditSink implements AuditSink {

    private static final Logger log = LoggerFactory.getLogger(JdbcAuditSink.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate requiresNew;

    public JdbcAuditSink(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.requiresNew = new TransactionTemplate(transactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public void append(AuditEvent event) {
        try {
            requiresNew.execute(status -> {
                jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(event.tenantId()));
                jdbc.queryForObject("""
                        SELECT audit.append_audit_log(
                            ?::bigint, ?::bigint, ?, ?, ?::bigint, ?, ?, ?, ?::jsonb,
                            NULL::inet, ?, ?, ?::bigint, ?, NULL::text
                        )::text
                        """,
                        String.class,
                        event.tenantId(),
                        event.id(),
                        event.action(),
                        event.result(),
                        event.actorUserId(),
                        "ai-assistant",
                        "ai.draft",
                        event.resourceId(),
                        event.detailJson() == null ? "{}" : event.detailJson(),
                        event.traceId(),
                        event.requestId(),
                        event.confirmedBy(),
                        event.dataScope());
                return null;
            });
        } catch (RuntimeException ex) {
            log.error("audit append failed request_id={} action={} tenant_id={} result={}",
                    event.requestId(), event.action(), event.tenantId(), event.result());
            if (ex instanceof AiException ai) {
                throw ai;
            }
            throw new AiException(AiErrorCode.AUDIT_FAILED, "审计写入失败");
        }
    }
}
