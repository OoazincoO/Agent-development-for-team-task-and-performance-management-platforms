package com.teamtask.aiassistant.draft;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class DraftRepository {

    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;

    public DraftRepository(JdbcTemplate jdbc, ObjectMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    @Transactional
    public void insert(DraftRecord draft) {
        bind();
        jdbc.update("""
                INSERT INTO ai.draft (
                    tenant_id, id, feature, owner_id, target_type, target_id, content, schema_ver,
                    prompt_version, model, trace_id, status, idempotency_key, idempotency_version,
                    applied_refs, repair_retries, degrade_reason, warnings, version, created_at, expires_at
                ) VALUES (?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb), ?, ?, cast(? as jsonb), ?, ?, ?)
                """,
                draft.tenantId(),
                draft.id(),
                draft.feature(),
                draft.ownerId(),
                draft.targetType(),
                draft.targetId(),
                draft.sealedContent().toString(),
                draft.schemaVer(),
                draft.promptVersion(),
                draft.model(),
                draft.traceId(),
                draft.status(),
                draft.idempotencyKey(),
                draft.idempotencyVersion(),
                draft.appliedRefs() == null ? null : draft.appliedRefs().toString(),
                draft.repairRetries(),
                draft.degradeReason(),
                draft.warnings().toString(),
                draft.version(),
                Timestamp.from(draft.createdAt().toInstant()),
                Timestamp.from(draft.expiresAt().toInstant()));
    }

    @Transactional(readOnly = true)
    public Optional<DraftRecord> find(long id) {
        bind();
        var rows = jdbc.query("SELECT * FROM ai.draft WHERE id = ?", (rs, n) -> map(rs), id);
        return rows.stream().findFirst();
    }

    @Transactional
    public boolean updateDecision(long id, int expectedVersion, String status, OffsetDateTime decidedAt,
                                  BigDecimal editRatio, JsonNode editDetail, JsonNode appliedRefs,
                                  String idempotencyKey, int idempotencyVersion) {
        bind();
        int n = jdbc.update("""
                UPDATE ai.draft
                   SET status = ?, decided_at = ?, edit_ratio = ?, edit_detail = cast(? as jsonb),
                       applied_refs = cast(? as jsonb), idempotency_key = ?, idempotency_version = ?,
                       version = version + 1
                 WHERE id = ? AND version = ?
                """,
                status,
                decidedAt == null ? null : Timestamp.from(decidedAt.toInstant()),
                editRatio,
                editDetail == null ? null : editDetail.toString(),
                appliedRefs == null ? null : appliedRefs.toString(),
                idempotencyKey,
                idempotencyVersion,
                id,
                expectedVersion);
        return n == 1;
    }

    @Transactional
    public void outbox(long tenantId, String eventType, long aggregateId, JsonNode payload, String traceId) {
        bind();
        jdbc.update("""
                INSERT INTO ai.outbox_event (tenant_id, event_type, aggregate_id, payload, trace_id)
                VALUES (?, ?, ?, cast(? as jsonb), ?)
                """, tenantId, eventType, aggregateId, payload.toString(), traceId);
    }

    private void bind() {
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(TenantContext.require()));
    }

    private DraftRecord map(ResultSet rs) throws SQLException {
        return new DraftRecord(
                rs.getLong("tenant_id"),
                rs.getLong("id"),
                rs.getString("feature"),
                rs.getLong("owner_id"),
                rs.getString("target_type"),
                (Long) rs.getObject("target_id"),
                readJson(rs.getString("content")),
                rs.getString("schema_ver"),
                rs.getString("prompt_version"),
                rs.getString("model"),
                rs.getString("trace_id"),
                rs.getString("status"),
                rs.getString("idempotency_key"),
                rs.getInt("idempotency_version"),
                readJson(rs.getString("applied_refs")),
                rs.getBigDecimal("edit_ratio"),
                readJson(rs.getString("edit_detail")),
                rs.getInt("repair_retries"),
                rs.getString("degrade_reason"),
                readJson(rs.getString("warnings")),
                rs.getInt("version"),
                time(rs, "created_at"),
                time(rs, "decided_at"),
                time(rs, "expires_at"));
    }

    private JsonNode readJson(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return mapper.readTree(raw);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static OffsetDateTime time(ResultSet rs, String column) throws SQLException {
        Timestamp ts = rs.getTimestamp(column);
        if (ts == null) {
            return null;
        }
        return ts.toInstant().atOffset(ZoneOffset.UTC);
    }
}
