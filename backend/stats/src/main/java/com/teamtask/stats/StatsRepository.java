package com.teamtask.stats;

import com.teamtask.common.security.DataScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Repository
@Transactional
public class StatsRepository {

    private final JdbcTemplate jdbc;

    public StatsRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<StatsRows.TaskStatRow> listVisibleTasks(
            long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        Filter filter = visibleTaskFilter(tenantId, scope, actorId, deptIds);
        String sql = """
                SELECT t.id, t.status, t.close_reason, t.assignee_id, t.dept_id, t.creator_id,
                       t.due_date, t.baseline_due_date, t.is_leaf, t.is_backfill, t.created_at,
                       t.first_in_progress_at, t.last_submitted_at, t.accepted_submitted_at, t.completed_at
                FROM biz.task t
                WHERE t.deleted = false AND
                """ + filter.sql();
        return jdbc.query(sql, (rs, n) -> mapTask(rs), filter.args().toArray());
    }

    public List<StatsRows.DueChangeStatRow> listVisibleDueChanges(
            long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        Filter filter = visibleTaskFilter(tenantId, scope, actorId, deptIds);
        String sql = """
                SELECT c.task_id, c.old_due_date, c.new_due_date, c.reason_type, c.resets_baseline,
                       COALESCE(c.decided_at, c.created_at) AS occurred_at
                FROM biz.task_due_change c
                JOIN biz.task t ON t.tenant_id = c.tenant_id AND t.id = c.task_id
                WHERE t.deleted = false
                  AND c.status IN ('APPROVED', 'APPLIED')
                  AND
                """ + filter.sql();
        return jdbc.query(sql, (rs, n) -> new StatsRows.DueChangeStatRow(
                rs.getLong("task_id"),
                rs.getDate("old_due_date").toLocalDate(),
                rs.getDate("new_due_date").toLocalDate(),
                rs.getString("reason_type"),
                rs.getBoolean("resets_baseline"),
                rs.getTimestamp("occurred_at").toInstant()), filter.args().toArray());
    }

    public List<StatsRows.LlmUsageStatRow> listLlmUsage(
            long tenantId, DataScope scope, List<Long> deptIds, Instant fromInclusive, Instant toExclusive) {
        Filter filter = usageScopeFilter(tenantId, scope, deptIds, "u");
        String sql = """
                SELECT u.call_mode, u.logical_model, u.status, u.degrade_reason, v.real_model_ok,
                       u.input_tokens, u.output_tokens, u.cost, u.started_at, u.dept_id
                FROM obs.llm_usage u
                JOIN obs.v_llm_real_model_call v
                  ON v.tenant_id = u.tenant_id
                 AND v.gateway_request_id = u.gateway_request_id
                 AND v.started_at = u.started_at
                WHERE u.started_at >= ? AND u.started_at < ? AND
                """ + filter.sql();
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(fromInclusive));
        args.add(Timestamp.from(toExclusive));
        args.addAll(filter.args());
        return jdbc.query(sql, (rs, n) -> new StatsRows.LlmUsageStatRow(
                rs.getString("call_mode"),
                rs.getString("logical_model"),
                rs.getString("status"),
                rs.getString("degrade_reason"),
                rs.getBoolean("real_model_ok"),
                rs.getInt("input_tokens"),
                rs.getInt("output_tokens"),
                rs.getBigDecimal("cost") == null ? BigDecimal.ZERO : rs.getBigDecimal("cost"),
                rs.getTimestamp("started_at").toInstant(),
                (Long) rs.getObject("dept_id")), args.toArray());
    }

    public List<StatsRows.AiTraceStatRow> listAiTraces(
            long tenantId, DataScope scope, List<Long> deptIds, Instant fromInclusive, Instant toExclusive) {
        Filter filter = usageScopeFilter(tenantId, scope, deptIds, "t");
        String sql = """
                SELECT t.duration_ms, t.is_replay, t.started_at, t.dept_id
                FROM obs.ai_trace t
                WHERE t.started_at >= ? AND t.started_at < ? AND
                """ + filter.sql();
        List<Object> args = new ArrayList<>();
        args.add(Timestamp.from(fromInclusive));
        args.add(Timestamp.from(toExclusive));
        args.addAll(filter.args());
        return jdbc.query(sql, (rs, n) -> new StatsRows.AiTraceStatRow(
                (Integer) rs.getObject("duration_ms"),
                rs.getBoolean("is_replay"),
                rs.getTimestamp("started_at").toInstant(),
                (Long) rs.getObject("dept_id")), args.toArray());
    }

    private static StatsRows.TaskStatRow mapTask(ResultSet rs) throws SQLException {
        Date baseline = rs.getDate("baseline_due_date");
        Timestamp first = rs.getTimestamp("first_in_progress_at");
        Timestamp lastSubmit = rs.getTimestamp("last_submitted_at");
        Timestamp accepted = rs.getTimestamp("accepted_submitted_at");
        Timestamp completed = rs.getTimestamp("completed_at");
        return new StatsRows.TaskStatRow(
                rs.getLong("id"),
                rs.getString("status"),
                rs.getString("close_reason"),
                rs.getLong("assignee_id"),
                rs.getLong("dept_id"),
                rs.getLong("creator_id"),
                rs.getDate("due_date").toLocalDate(),
                baseline == null ? null : baseline.toLocalDate(),
                rs.getBoolean("is_leaf"),
                rs.getBoolean("is_backfill"),
                rs.getTimestamp("created_at").toInstant(),
                first == null ? null : first.toInstant(),
                lastSubmit == null ? null : lastSubmit.toInstant(),
                accepted == null ? null : accepted.toInstant(),
                completed == null ? null : completed.toInstant());
    }

    private static Filter visibleTaskFilter(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        StringBuilder sql = new StringBuilder("t.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        switch (scope) {
            case ALL -> {
                return new Filter(sql.toString(), args);
            }
            case SELF -> {
                sql.append("""
                         AND (t.assignee_id = ? OR t.creator_id = ? OR EXISTS (
                            SELECT 1 FROM biz.task_participant p
                            WHERE p.tenant_id = t.tenant_id AND p.task_id = t.id AND p.user_id = ?
                         ))
                        """);
                args.add(actorId);
                args.add(actorId);
                args.add(actorId);
                return new Filter(sql.toString(), args);
            }
            case DEPT_AND_SUB -> {
                sql.append(" AND (");
                if (deptIds != null && !deptIds.isEmpty()) {
                    sql.append("t.dept_id IN (");
                    sql.append(String.join(",", deptIds.stream().map(id -> "?").toList()));
                    sql.append(") OR ");
                    args.addAll(deptIds);
                }
                sql.append("""
                        t.assignee_id = ? OR t.creator_id = ? OR EXISTS (
                            SELECT 1 FROM biz.task_participant p
                            WHERE p.tenant_id = t.tenant_id AND p.task_id = t.id AND p.user_id = ?
                        ))
                        """);
                args.add(actorId);
                args.add(actorId);
                args.add(actorId);
                return new Filter(sql.toString(), args);
            }
        }
        return new Filter(sql.toString(), args);
    }

    private static Filter usageScopeFilter(long tenantId, DataScope scope, List<Long> deptIds, String alias) {
        StringBuilder sql = new StringBuilder(alias + ".tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        if (scope == DataScope.ALL) {
            return new Filter(sql.toString(), args);
        }
        if (scope == DataScope.DEPT_AND_SUB && deptIds != null && !deptIds.isEmpty()) {
            sql.append(" AND ").append(alias).append(".dept_id IN (");
            sql.append(String.join(",", deptIds.stream().map(id -> "?").toList()));
            sql.append(")");
            args.addAll(deptIds);
            return new Filter(sql.toString(), args);
        }
        sql.append(" AND 1 = 0");
        return new Filter(sql.toString(), args);
    }

    private record Filter(String sql, List<Object> args) {
    }
}
