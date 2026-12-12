package com.teamtask.aiassistant.trace;

import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.Ids;
import com.teamtask.aiassistant.tenant.TenantContext;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
@ConditionalOnProperty(name = "ai.trace.sink", havingValue = "jdbc")
public class TraceStore implements AiTraceSink {

    private static final Set<String> DEGRADE_REASONS = Set.of(
            "RETRY_EXHAUSTED", "FAST_MODEL", "BACKUP_MODEL", "QUOTA_90", "QUOTA_100",
            "COST_GUARD", "CIRCUIT_OPEN", "UPSTREAM_AUTH", "UPSTREAM_BALANCE", "KEY_REVOKED");
    private static final Set<String> REPAIR_KINDS = Set.of("SCHEMA", "BUSINESS_RULE", "BOTH");
    private static final Set<String> OUTCOMES = Set.of(
            "PENDING", "ACCEPTED", "MODIFIED", "REJECTED", "REVERTED", "IGNORED", "NA");

    private final JdbcTemplate jdbc;

    public TraceStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public void save(UserPrincipal user, String traceId, String feature, TraceSession session, Instant started, Instant ended) {
        TenantContext.set(user.tenantId());
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(user.tenantId()));
        int duration = (int) Math.max(0, ended.toEpochMilli() - started.toEpochMilli());
        String modelFinal = logical(session.modelFinal() == null ? session.logicalModel() : session.modelFinal());
        String modelRequested = logical(session.modelRequested() == null ? modelFinal : session.modelRequested());
        int hit = Math.max(0, session.cacheHitTokens());
        int miss = Math.max(0, session.cacheMissTokens());
        if (hit + miss == 0) {
            miss = Math.max(0, session.inputTokens());
        }
        String gatewayRequestId = gatewayId(session);
        String outcome = outcome(session.outcome());
        jdbc.update("""
                INSERT INTO obs.ai_trace (
                    trace_id, tenant_id, feature, trigger_type, user_id, dept_id, role_code, data_scope,
                    biz_task_id, prompt_id, prompt_version, model_requested, model_final, model_config_version,
                    is_replay, llm_calls, tool_calls, input_tokens, output_tokens, total_cost, cache_hit_any,
                    degraded, degrade_level, simplified_flag_sent, ttft_ms, duration_ms, status, error_code,
                    timeout_kind, guardrail_blocked, draft_id, outcome, outcome_at, edit_ratio, started_at, ended_at
                ) VALUES (
                    ?, ?, ?, 'USER', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false, ?, ?, ?, ?, ?, ?
                )
                """,
                traceId,
                user.tenantId(),
                feature,
                user.userId(),
                user.deptId(),
                clip(user.role(), 16),
                clip(user.dataScope(), 16),
                session.bizTaskId(),
                clip(session.promptId(), 64),
                clip(session.promptVersion(), 32),
                modelRequested,
                modelFinal,
                session.modelConfigVersion(),
                session.replay(),
                (short) session.llmCalls(),
                (short) session.toolCalls(),
                hit + miss,
                Math.max(0, session.outputTokens()),
                session.cost() == null ? BigDecimal.ZERO : session.cost(),
                hit > 0,
                session.degraded(),
                degradeLevel(session.degradeLevel()),
                session.simplifiedFlag(),
                session.ttftMs(),
                duration,
                status(session.status()),
                clip(session.errorCode(), 32),
                timeout(session.timeoutKind()),
                session.draftId(),
                outcome,
                "PENDING".equals(outcome) ? null : Timestamp.from(ended),
                session.editRatio(),
                Timestamp.from(started),
                Timestamp.from(ended));
        jdbc.update("""
                INSERT INTO obs.llm_usage (
                    gateway_request_id, tenant_id, dept_id, user_id, trace_id, feature, call_kind,
                    prompt_id, prompt_version, model_requested, model_final, logical_model, model_config_version,
                    trigger_type, quota_pool, repair_retries, repair_kind, input_tokens, prompt_cache_hit_tokens,
                    prompt_cache_miss_tokens, output_tokens, cost, degraded, degrade_reason, cache_hit,
                    duration_ms, status, input_hash, started_at
                ) VALUES (
                    ?, ?, ?, ?, ?, ?, 'CHAT', ?, ?, ?, ?, ?, ?, 'USER', 'MANUAL', ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?
                )
                """,
                gatewayRequestId,
                user.tenantId(),
                user.deptId(),
                user.userId(),
                traceId,
                feature,
                clip(session.promptId(), 64),
                clip(session.promptVersion(), 32),
                modelRequested,
                modelFinal,
                "RULE_TEMPLATE".equals(modelFinal) ? "RULE_TEMPLATE" : modelFinal,
                session.modelConfigVersion() == null ? 0 : session.modelConfigVersion(),
                (short) Math.min(1, Math.max(0, session.repairRetries())),
                repairKind(session.repairKind()),
                hit + miss,
                hit,
                miss,
                Math.max(0, session.outputTokens()),
                session.cost() == null ? BigDecimal.ZERO : session.cost(),
                session.degraded(),
                degradeReason(session.degradeReason()),
                hit > 0,
                duration,
                "ERROR".equals(session.status()) ? "ERROR" : "OK",
                session.inputHash(),
                Timestamp.from(started));
        int seq = 1;
        for (TraceSession.Span span : session.spans()) {
            String spanGateway = span.gatewayRequestId();
            if (spanGateway == null || spanGateway.length() != 26) {
                spanGateway = null;
            }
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
                    clip(span.name(), 64),
                    seq++,
                    feature,
                    spanGateway,
                    logicalOrNull(span.model()),
                    clip(session.promptVersion(), 32),
                    span.inputTokens(),
                    span.outputTokens(),
                    span.cost(),
                    span.cacheHit(),
                    clip(span.toolName(), 64),
                    span.argsHash(),
                    span.httpStatus(),
                    span.rows(),
                    "ERROR".equals(span.status()) ? "ERROR" : "OK",
                    clip(span.errorCode(), 32),
                    Timestamp.from(started),
                    Math.max(0, span.durationMs()));
        }
    }

    @Override
    @Transactional
    public void updateOutcome(long tenantId, String traceId, String outcome, BigDecimal editRatio) {
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(tenantId));
        jdbc.update("""
                UPDATE obs.ai_trace
                   SET outcome = ?, outcome_at = now(), edit_ratio = ?
                 WHERE tenant_id = ? AND trace_id = ?
                """, outcome(outcome), editRatio, tenantId, traceId);
    }

    static String logical(String name) {
        if (name == null || name.isBlank() || "对话模型".equals(name) || "chat".equalsIgnoreCase(name)) {
            return "CHAT";
        }
        if ("推理模型".equals(name) || "reasoner".equalsIgnoreCase(name)) {
            return "REASONER";
        }
        if ("RULE_TEMPLATE".equals(name)) {
            return "RULE_TEMPLATE";
        }
        return "CHAT";
    }

    private static String logicalOrNull(String name) {
        return name == null ? null : logical(name);
    }

    private static String degradeLevel(String level) {
        if ("FAST_MODEL".equals(level) || "RULE_TEMPLATE".equals(level)) {
            return level;
        }
        return null;
    }

    private static String degradeReason(String reason) {
        return reason != null && DEGRADE_REASONS.contains(reason) ? reason : null;
    }

    private static String repairKind(String kind) {
        if (kind == null || !REPAIR_KINDS.contains(kind) || kind.length() > 12) {
            return null;
        }
        return kind;
    }

    static String outcome(String outcome) {
        if (outcome != null && OUTCOMES.contains(outcome)) {
            return outcome;
        }
        return "IGNORED";
    }

    private static String status(String status) {
        if ("RUNNING".equals(status) || "OK".equals(status) || "ERROR".equals(status) || "CANCELLED".equals(status)) {
            return status;
        }
        return "ERROR";
    }

    private static String timeout(String kind) {
        if ("total".equals(kind) || "idle".equals(kind) || "request".equals(kind)) {
            return kind;
        }
        return null;
    }

    private static String gatewayId(TraceSession session) {
        for (TraceSession.Span span : session.spans()) {
            if (span.gatewayRequestId() != null && span.gatewayRequestId().length() == 26) {
                return span.gatewayRequestId();
            }
        }
        return Ids.ulid();
    }

    private static String clip(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
