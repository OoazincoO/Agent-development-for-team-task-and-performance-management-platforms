package com.teamtask.llmgw.usage;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.sql.Types;
import java.util.List;

public final class JdbcLlmUsageStore implements LlmUsageStore {

    private static final String INSERT_SQL = """
            INSERT INTO obs.llm_usage (
                gateway_request_id, tenant_id, dept_id, user_id, trace_id, feature, prompt_id, prompt_version,
                model_requested, model_final, logical_model, actual_model, thinking_mode, model_config_version,
                credential_id, credential_is_platform_default, call_mode, upstream_status, price_band,
                trigger_type, user_action, quota_pool, attempt_count, input_tokens,
                prompt_cache_hit_tokens, prompt_cache_miss_tokens, output_tokens, reasoning_tokens,
                reasoning_content_returned, repair_retries, repair_kind, schema_valid, stream_repairing,
                cost_guard_triggered, token_estimated, cacheable, cache_hit, degraded, degrade_reason,
                cost, duration_ms, status, error_code, input_hash, started_at)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """;

    private final JdbcTemplate jdbc;

    public JdbcLlmUsageStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(LlmUsageRecord row) {
        if (row.inputTokens() != row.promptCacheHitTokens() + row.promptCacheMissTokens()) {
            throw new IllegalStateException("input_tokens must equal prompt_cache_hit_tokens + prompt_cache_miss_tokens");
        }
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            boolean restoreAutoCommit = connection.getAutoCommit();
            if (restoreAutoCommit) {
                connection.setAutoCommit(false);
            }
            try {
                // 分区表 FORCE RLS，llmgw_rw 是 NOBYPASSRLS，INSERT 必须带上当前租户。
                try (PreparedStatement tenant = connection.prepareStatement(
                        "SELECT set_config('app.tenant_id', ?, true)")) {
                    tenant.setString(1, Long.toString(row.tenantId()));
                    tenant.execute();
                }
                try (PreparedStatement ps = connection.prepareStatement(INSERT_SQL)) {
                    bind(ps, row);
                    ps.executeUpdate();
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

    private static void bind(PreparedStatement ps, LlmUsageRecord row) throws SQLException {
        int i = 1;
        ps.setString(i++, row.gatewayRequestId());
        ps.setLong(i++, row.tenantId());
        setLong(ps, i++, row.deptId());
        setLong(ps, i++, row.userId());
        ps.setString(i++, row.traceId());
        ps.setString(i++, row.feature());
        ps.setString(i++, row.promptId());
        ps.setString(i++, row.promptVersion());
        ps.setString(i++, row.modelRequested());
        ps.setString(i++, row.modelFinal());
        ps.setString(i++, UsageColumns.logicalModel(row.logicalModel()));
        ps.setString(i++, row.actualModel());
        ps.setString(i++, row.thinkingMode());
        ps.setInt(i++, row.modelConfigVersion());
        setLong(ps, i++, row.credentialId());
        setBoolean(ps, i++, row.credentialIsPlatformDefault());
        ps.setString(i++, row.callMode());
        setInteger(ps, i++, row.upstreamStatus());
        ps.setString(i++, row.priceBand());
        ps.setString(i++, row.triggerType());
        ps.setString(i++, row.userAction());
        ps.setString(i++, row.quotaPool());
        ps.setInt(i++, row.attemptCount());
        ps.setInt(i++, row.inputTokens());
        ps.setInt(i++, row.promptCacheHitTokens());
        ps.setInt(i++, row.promptCacheMissTokens());
        ps.setInt(i++, row.outputTokens());
        setInteger(ps, i++, row.reasoningTokens());
        ps.setBoolean(i++, row.reasoningContentReturned());
        ps.setInt(i++, row.repairRetries());
        ps.setString(i++, row.repairKind());
        setBoolean(ps, i++, row.schemaValid());
        ps.setBoolean(i++, row.streamRepairing());
        ps.setBoolean(i++, row.costGuardTriggered());
        ps.setBoolean(i++, row.tokenEstimated());
        ps.setBoolean(i++, row.cacheable());
        ps.setBoolean(i++, row.cacheHit());
        ps.setBoolean(i++, row.degraded());
        ps.setString(i++, row.degradeReason());
        ps.setBigDecimal(i++, row.cost());
        ps.setInt(i++, row.durationMs());
        ps.setString(i++, row.status());
        ps.setString(i++, row.errorCode());
        ps.setString(i++, row.inputHash());
        ps.setTimestamp(i, Timestamp.from(row.startedAt()));
    }

    private static void setLong(PreparedStatement ps, int index, Long value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BIGINT);
        } else {
            ps.setLong(index, value);
        }
    }

    private static void setInteger(PreparedStatement ps, int index, Integer value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.INTEGER);
        } else {
            ps.setInt(index, value);
        }
    }

    private static void setBoolean(PreparedStatement ps, int index, Boolean value) throws SQLException {
        if (value == null) {
            ps.setNull(index, Types.BOOLEAN);
        } else {
            ps.setBoolean(index, value);
        }
    }

    @Override
    public List<LlmUsageRecord> findAll() {
        throw new UnsupportedOperationException("jdbc usage reads are not part of this skeleton");
    }
}
