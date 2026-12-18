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
        append(record);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordInNewTransaction(AuditRecord record) {
        append(record);
    }

    /**
     * 唯一的审计写入入口。哈希链由数据库函数 {@code audit.append_audit_log} 及其触发器维护。
     */
    private void append(AuditRecord record) {
        ClientRequest.Info client = ClientRequest.get();
        String traceId = TraceIds.current();
        String requestId = client == null || client.requestId() == null || client.requestId().isBlank()
                ? traceId : client.requestId();
        jdbc.query(
                """
                SELECT id FROM audit.append_audit_log(
                    ?, ?, ?, ?, ?, NULL, ?, ?, CAST(? AS jsonb), CAST(? AS inet), ?, ?, ?, ?, ?
                )
                """,
                rs -> null,
                record.tenantId(),
                ids.next(),
                record.action(),
                record.result(),
                record.actorUserId(),
                record.resourceType(),
                record.resourceId(),
                detailJson(record.detail()),
                client == null ? null : inetOrNull(client.ip()),
                empty(traceId),
                requestId,
                record.confirmedBy(),
                record.dataScope(),
                client == null ? null : client.userAgent());
    }

    private String detailJson(Map<String, Object> detail) {
        Map<String, Object> safe = new LinkedHashMap<>();
        if (detail != null) {
            detail.forEach((key, value) -> {
                if (key != null && DROPPED.contains(key.toLowerCase(Locale.ROOT))) {
                    return;
                }
                safe.put(key, value);
            });
        }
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
}
