package com.teamtask.app.audit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.teamtask.common.web.ClientRequest;
import com.teamtask.common.web.TraceIds;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Service
public class AuditService implements AuditSink {

    private static final Set<String> DROPPED = Set.of(
            "password", "token", "secret", "email", "phone", "authorization", "otp", "captcha");

    private final JdbcTemplate jdbc;
    private final SnowflakeIdGenerator ids;
    private final ObjectMapper json;

    public AuditService(JdbcTemplate jdbc, SnowflakeIdGenerator ids, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.ids = ids;
        this.json = objectMapper.copy().configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void record(AuditRecord record) {
        insert(record);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordInNewTransaction(AuditRecord record) {
        insert(record);
    }

    private void insert(AuditRecord record) {
        jdbc.query("SELECT pg_advisory_xact_lock(?)", rs -> null, record.tenantId());
        String previous = jdbc.query(
                """
                SELECT hash FROM audit.audit_log
                WHERE tenant_id = ?
                ORDER BY created_at DESC, id DESC
                LIMIT 1
                """,
                rs -> rs.next() ? rs.getString(1) : null,
                record.tenantId());
        long id = ids.next();
        Instant createdAt = Instant.now();
        String detailJson = detailJson(record.detail());
        ClientRequest.Info client = ClientRequest.get();
        String traceId = TraceIds.current();
        String requestId = client == null || client.requestId() == null || client.requestId().isBlank()
                ? traceId : client.requestId();
        String hash = sha256(String.join("\n",
                previous == null ? "" : previous,
                Long.toString(record.tenantId()),
                Long.toString(id),
                record.actorUserId() == null ? "" : Long.toString(record.actorUserId()),
                record.action(),
                empty(record.resourceType()),
                empty(record.resourceId()),
                record.result(),
                empty(record.dataScope()),
                empty(traceId),
                empty(requestId),
                Long.toString(createdAt.toEpochMilli()),
                detailJson));
        jdbc.update(
                """
                INSERT INTO audit.audit_log (
                    tenant_id, id, actor_user_id, action, resource_type, resource_id, result,
                    detail, ip, trace_id, prev_hash, hash, data_scope, request_id, user_agent, created_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), CAST(? AS inet), ?, ?, ?, ?, ?, ?, ?)
                """,
                record.tenantId(),
                id,
                record.actorUserId(),
                record.action(),
                record.resourceType(),
                record.resourceId(),
                record.result(),
                detailJson,
                client == null ? null : inetOrNull(client.ip()),
                empty(traceId),
                previous,
                hash,
                record.dataScope(),
                requestId,
                client == null ? null : client.userAgent(),
                Timestamp.from(createdAt));
    }

    private String detailJson(Map<String, Object> detail) {
        Map<String, Object> safe = new LinkedHashMap<>();
        detail.forEach((key, value) -> {
            if (key != null && DROPPED.contains(key.toLowerCase(Locale.ROOT))) {
                return;
            }
            safe.put(key, value);
        });
        try {
            return json.writeValueAsString(safe);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return "{}";
        }
    }

    private static String inetOrNull(String ip) {
        if (ip == null || ip.isBlank() || ip.length() > 64 || !ip.matches("[0-9A-Fa-f:.]+")) {
            return null;
        }
        return ip;
    }

    private static String empty(String value) {
        return value == null ? "" : value;
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
