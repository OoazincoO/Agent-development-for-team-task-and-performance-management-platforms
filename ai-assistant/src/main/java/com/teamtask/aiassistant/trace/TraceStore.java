package com.teamtask.aiassistant.trace;

import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.Ids;
import com.teamtask.aiassistant.tenant.TenantContext;
import java.sql.Timestamp;
import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TraceStore {

    private final JdbcTemplate jdbc;

    public TraceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public void save(UserPrincipal user, String traceId, String feature, TraceSession session, Instant started, Instant ended) {
        TenantContext.set(user.tenantId());
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(user.tenantId()));
        jdbc.update("""
                INSERT INTO obs.ai_trace (
                    trace_id, tenant_id, feature, trigger_type, user_id, dept_id, role_code, data_scope,
                    biz_task_id, prompt_id, prompt_version, model_requested, model_final, model_config_version,
                    logical_model, repair_retries, repair_kind, degrade_reason, degraded, degrade_level,
                    simplified_flag_sent, is_replay, llm_calls, tool_calls, input_tokens, output_tokens,
                    prompt_cache_hit_tokens, prompt_cache_miss_tokens, total_cost, input_hash, ttft_ms,
                    duration_ms, status, error_code, timeout_kind, guardrail_suspect, guardrail_blocked,
                    draft_id, outcome, outcome_at, edit_ratio, started_at, ended_at, attributes
                ) VALUES (
                    ?, ?, ?, 'USER', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, ?, ?, ?, ?, ?, '{}'::jsonb
                )
                """,
                traceId,
                user.tenantId(),
                feature,
                user.userId(),
                user.deptId(),
                user.role(),
                user.dataScope(),
                session.bizTaskId(),
                session.promptId(),
                session.promptVersion(),
                session.modelRequested(),
                session.modelFinal(),
                session.modelConfigVersion(),
                session.logicalModel(),
                session.repairRetries(),
                session.repairKind(),
                session.degradeReason(),
                session.degraded(),
                session.degradeLevel(),
                session.simplifiedFlag(),
                session.replay(),
                session.llmCalls(),
                session.toolCalls(),
                session.inputTokens(),
                session.outputTokens(),
                session.cacheHitTokens(),
                session.cacheMissTokens(),
                session.cost(),
                session.inputHash(),
                session.ttftMs(),
                (int) Math.max(0, ended.toEpochMilli() - started.toEpochMilli()),
                session.status(),
                session.errorCode(),
                session.timeoutKind(),
                session.suspect(),
                session.draftId(),
                session.outcome(),
                "PENDING".equals(session.outcome()) ? null : Timestamp.from(ended),
                session.editRatio(),
                Timestamp.from(started),
                Timestamp.from(ended));
        int seq = 1;
        for (TraceSession.Span span : session.spans()) {
            jdbc.update("""
                    INSERT INTO obs.ai_span (
                        span_id, trace_id, tenant_id, span_type, name, seq, feature, gateway_request_id,
                        model, prompt_version, input_tokens, output_tokens, cost, cache_hit, tool_name,
                        tool_args_hash, http_status, rows_returned, status, error_code, started_at, duration_ms
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    span.spanId() == null ? Ids.spanId() : span.spanId(),
                    traceId,
                    user.tenantId(),
                    span.spanType(),
                    span.name(),
                    seq++,
                    feature,
                    span.gatewayRequestId(),
                    span.model(),
                    session.promptVersion(),
                    span.inputTokens(),
                    span.outputTokens(),
                    span.cost(),
                    span.cacheHit(),
                    span.toolName(),
                    span.argsHash(),
                    span.httpStatus(),
                    span.rows(),
                    span.status(),
                    span.errorCode(),
                    Timestamp.from(started),
                    span.durationMs());
        }
    }

    @Transactional
    public void updateOutcome(long tenantId, String traceId, String outcome, java.math.BigDecimal editRatio) {
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(tenantId));
        jdbc.update("""
                UPDATE obs.ai_trace
                   SET outcome = ?, outcome_at = now(), edit_ratio = ?
                 WHERE trace_id = ?
                """, outcome, editRatio, traceId);
    }
}
