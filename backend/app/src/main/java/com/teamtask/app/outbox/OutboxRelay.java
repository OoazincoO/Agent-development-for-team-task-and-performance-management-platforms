package com.teamtask.app.outbox;

import com.teamtask.common.tenant.TenantContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Component
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;

    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final TransactionTemplate transactions;

    public OutboxRelay(JdbcTemplate jdbc, RabbitTemplate rabbit, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Scheduled(fixedDelayString = "${app.outbox.poll-ms:2000}")
    public void poll() {
        try {
            publishPending();
        } catch (RuntimeException ex) {
            log.warn("outbox relay poll failed: {}", ex.getMessage());
        }
    }

    public int publishPending() {
        List<Long> tenants = jdbc.query("SELECT tenant_id FROM biz.list_tenant_ids()", (rs, n) -> rs.getLong(1));
        int published = 0;
        Long previous = TenantContext.get();
        try {
            for (Long tenantId : tenants) {
                TenantContext.set(tenantId);
                Integer count = transactions.execute(status -> publishTenantBatch(tenantId));
                published += count == null ? 0 : count;
            }
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
        return published;
    }

    private int publishTenantBatch(long tenantId) {
        List<OutboxRow> rows = jdbc.query(
                """
                SELECT id, tenant_id, event_type, payload::text, traceparent
                FROM biz.outbox_event
                WHERE tenant_id = ? AND published_at IS NULL
                ORDER BY created_at, id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """,
                (rs, n) -> new OutboxRow(
                        rs.getLong("id"),
                        rs.getLong("tenant_id"),
                        rs.getString("event_type"),
                        rs.getString("payload"),
                        rs.getString("traceparent")),
                tenantId, BATCH);
        int published = 0;
        for (OutboxRow row : rows) {
            try {
                MessageProperties properties = new MessageProperties();
                properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
                properties.setMessageId(Long.toString(row.id()));
                properties.setHeader("tenant_id", Long.toString(row.tenantId()));
                properties.setHeader("message_id", Long.toString(row.id()));
                if (row.traceparent() != null && !row.traceparent().isBlank()) {
                    properties.setHeader("traceparent", row.traceparent());
                }
                Message message = MessageBuilder.withBody(row.payload().getBytes(StandardCharsets.UTF_8))
                        .andProperties(properties)
                        .build();
                rabbit.send(RabbitTopology.EXCHANGE, row.eventType(), message);
                jdbc.update(
                        """
                        UPDATE biz.outbox_event
                        SET published_at = now(), attempts = attempts + 1, last_error = NULL
                        WHERE tenant_id = ? AND id = ?
                        """,
                        row.tenantId(), row.id());
                published++;
            } catch (RuntimeException ex) {
                jdbc.update(
                        """
                        UPDATE biz.outbox_event
                        SET attempts = attempts + 1, last_error = ?
                        WHERE tenant_id = ? AND id = ?
                        """,
                        trimError(ex.getMessage()), row.tenantId(), row.id());
                log.warn("failed to publish outbox {}", row.id());
            }
        }
        return published;
    }

    private static String trimError(String message) {
        if (message == null) {
            return "publish failed";
        }
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    private record OutboxRow(long id, long tenantId, String eventType, String payload, String traceparent) {
    }
}
