package com.teamtask.app.outbox;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.teamtask.common.outbox.OutboxRecord;
import com.teamtask.common.outbox.OutboxSink;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OutboxService implements OutboxSink {

    private final JdbcTemplate jdbc;
    private final SnowflakeIdGenerator ids;
    private final ObjectMapper json;

    public OutboxService(JdbcTemplate jdbc, SnowflakeIdGenerator ids, ObjectMapper json) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.json = json;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(OutboxRecord record) {
        jdbc.update(
                """
                INSERT INTO biz.outbox_event (
                    tenant_id, id, aggregate_type, aggregate_id, event_type, event_version, payload, traceparent
                ) VALUES (?, ?, ?, ?, ?, 1, CAST(? AS jsonb), ?)
                """,
                record.tenantId(),
                ids.next(),
                record.aggregateType(),
                record.aggregateId(),
                record.eventType(),
                payloadJson(record),
                record.traceparent());
    }

    private String payloadJson(OutboxRecord record) {
        try {
            return json.writeValueAsString(record.payload());
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("outbox payload is not serializable", ex);
        }
    }
}
