package com.teamtask.app.obs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.common.tenant.TenantContext;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.util.List;

@Service
public class BizEventIngestService {

    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final TransactionTemplate transactions;

    public BizEventIngestService(
            JdbcTemplate jdbc, ObjectMapper json, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.json = json;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    public void ingest(Message message) {
        MessageProperties properties = message.getMessageProperties();
        String eventType = properties.getReceivedRoutingKey();
        if (eventType == null || eventType.isBlank()) {
            throw reject("missing routing key");
        }
        if (!BizEventTypes.ALLOWED.contains(eventType)) {
            throw reject("unsupported event type");
        }
        long tenantId = requiredLong(header(properties, "tenant_id"), "tenant_id");
        long eventId = requiredLong(firstNonBlank(
                header(properties, "message_id"), properties.getMessageId()), "message_id");
        String payload = new String(message.getBody(), StandardCharsets.UTF_8);
        JsonNode props = parsePayload(payload);
        String traceId = traceId(header(properties, "traceparent"));

        Long previous = TenantContext.get();
        TenantContext.set(tenantId);
        try {
            transactions.executeWithoutResult(status -> persist(tenantId, eventId, eventType, props, payload, traceId));
        } finally {
            if (previous == null) {
                TenantContext.clear();
            } else {
                TenantContext.set(previous);
            }
        }
    }

    private void persist(
            long tenantId, long eventId, String eventType, JsonNode props, String payload, String traceId) {
        Integer existing = jdbc.query(
                """
                SELECT 1 FROM obs.biz_event
                WHERE tenant_id = ? AND event_id = ?
                LIMIT 1
                """,
                rs -> rs.next() ? 1 : 0,
                tenantId, eventId);
        if (existing != null && existing == 1) {
            return;
        }
        OutboxSnapshot outbox = loadOutbox(tenantId, eventId);
        if (outbox == null) {
            throw new IllegalStateException("outbox event not found for " + eventId);
        }
        if (!eventType.equals(outbox.eventType())) {
            throw reject("routing key does not match outbox event type");
        }
        EventRefs refs = resolveRefs(tenantId, eventType, outbox, props);
        jdbc.update(
                """
                INSERT INTO obs.biz_event (
                    event_id, tenant_id, event_type, source, occurred_at,
                    user_id, dept_id, task_id, report_id, trace_id, props
                ) VALUES (?, ?, ?, 'OUTBOX', ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT (tenant_id, event_id, occurred_at) DO NOTHING
                """,
                eventId,
                tenantId,
                eventType,
                outbox.createdAt(),
                refs.userId(),
                refs.deptId(),
                refs.taskId(),
                refs.reportId(),
                traceId,
                payload == null || payload.isBlank() ? "{}" : payload);
    }

    private OutboxSnapshot loadOutbox(long tenantId, long eventId) {
        List<OutboxSnapshot> rows = jdbc.query(
                """
                SELECT id, tenant_id, aggregate_type, aggregate_id, event_type, created_at, traceparent
                FROM biz.outbox_event
                WHERE tenant_id = ? AND id = ?
                """,
                (rs, n) -> new OutboxSnapshot(
                        rs.getLong("id"),
                        rs.getLong("tenant_id"),
                        rs.getString("aggregate_type"),
                        rs.getLong("aggregate_id"),
                        rs.getString("event_type"),
                        rs.getTimestamp("created_at"),
                        rs.getString("traceparent")),
                tenantId, eventId);
        return rows.stream().findFirst().orElse(null);
    }

    private EventRefs resolveRefs(long tenantId, String eventType, OutboxSnapshot outbox, JsonNode props) {
        Long taskId = "task".equals(outbox.aggregateType())
                ? Long.valueOf(outbox.aggregateId()) : longOrNull(props, "task_id");
        Long reportId = "daily_report".equals(outbox.aggregateType())
                ? Long.valueOf(outbox.aggregateId()) : longOrNull(props, "report_id");
        Long userId = firstLong(props, "operator_id", "creator_id", "changed_by", "reviewer_id", "user_id");
        Long deptId = longOrNull(props, "dept_id");
        if (taskId != null && (userId == null || deptId == null)) {
            TaskSnapshot task = loadTask(tenantId, taskId);
            if (task != null) {
                if (deptId == null) {
                    deptId = task.deptId();
                }
                if (userId == null) {
                    userId = task.assigneeId();
                }
            }
        }
        if (reportId != null && (userId == null || deptId == null)) {
            ReportSnapshot report = loadReport(tenantId, reportId);
            if (report != null) {
                if (userId == null) {
                    userId = report.userId();
                }
                if (deptId == null) {
                    deptId = report.deptId();
                }
            }
        }
        return new EventRefs(userId, deptId, taskId, reportId);
    }

    private TaskSnapshot loadTask(long tenantId, long taskId) {
        List<TaskSnapshot> rows = jdbc.query(
                """
                SELECT assignee_id, dept_id FROM biz.task
                WHERE tenant_id = ? AND id = ?
                """,
                (rs, n) -> new TaskSnapshot(rs.getLong("assignee_id"), rs.getLong("dept_id")),
                tenantId, taskId);
        return rows.stream().findFirst().orElse(null);
    }

    private ReportSnapshot loadReport(long tenantId, long reportId) {
        List<ReportSnapshot> rows = jdbc.query(
                """
                SELECT user_id, dept_id FROM biz.daily_report
                WHERE tenant_id = ? AND id = ?
                """,
                (rs, n) -> new ReportSnapshot(rs.getLong("user_id"), rs.getLong("dept_id")),
                tenantId, reportId);
        return rows.stream().findFirst().orElse(null);
    }

    private JsonNode parsePayload(String payload) {
        try {
            JsonNode node = json.readTree(payload == null || payload.isBlank() ? "{}" : payload);
            if (node == null || !node.isObject()) {
                throw reject("payload must be a JSON object");
            }
            return node;
        } catch (AmqpRejectAndDontRequeueException ex) {
            throw ex;
        } catch (Exception ex) {
            throw reject("payload is not valid JSON");
        }
    }

    private static String header(MessageProperties properties, String name) {
        Object value = properties.getHeaders().get(name);
        if (value == null) {
            return null;
        }
        if (value instanceof byte[] bytes) {
            return new String(bytes, StandardCharsets.UTF_8);
        }
        return String.valueOf(value);
    }

    private static long requiredLong(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw reject("missing " + field);
        }
        try {
            long value = Long.parseLong(raw.trim());
            if (value <= 0) {
                throw reject(field + " must be positive");
            }
            return value;
        } catch (NumberFormatException ex) {
            throw reject(field + " is not a number");
        }
    }

    private static Long firstLong(JsonNode props, String... keys) {
        for (String key : keys) {
            Long value = longOrNull(props, key);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    private static Long longOrNull(JsonNode props, String key) {
        if (props == null || !props.has(key) || props.get(key).isNull()) {
            return null;
        }
        JsonNode node = props.get(key);
        if (node.isNumber()) {
            return node.longValue();
        }
        if (node.isTextual()) {
            try {
                return Long.parseLong(node.asText());
            } catch (NumberFormatException ex) {
                return null;
            }
        }
        return null;
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first;
        }
        return second;
    }

    static String traceId(String traceparent) {
        if (traceparent == null || traceparent.isBlank()) {
            return null;
        }
        String[] parts = traceparent.trim().split("-");
        if (parts.length >= 3 && parts[1].matches("[0-9a-f]{32}")) {
            return parts[1];
        }
        return null;
    }

    private static AmqpRejectAndDontRequeueException reject(String message) {
        return new AmqpRejectAndDontRequeueException(message);
    }

    private record OutboxSnapshot(
            long id,
            long tenantId,
            String aggregateType,
            long aggregateId,
            String eventType,
            Timestamp createdAt,
            String traceparent) {
    }

    private record EventRefs(Long userId, Long deptId, Long taskId, Long reportId) {
    }

    private record TaskSnapshot(long assigneeId, long deptId) {
    }

    private record ReportSnapshot(long userId, long deptId) {
    }
}
