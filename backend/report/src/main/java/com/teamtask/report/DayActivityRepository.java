package com.teamtask.report;

import com.teamtask.common.security.DataScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Repository
@Transactional
public class DayActivityRepository {

    private final JdbcTemplate jdbc;

    public DayActivityRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<TransitionActivity> transitions(
            long tenantId,
            DataScope scope,
            long actorId,
            List<Long> deptIds,
            Instant from,
            Instant to) {
        Filter filter = visibleInvolved(tenantId, scope, actorId, deptIds);
        String sql = """
                SELECT t.task_id, k.title, t.from_status, t.to_status, t.action, t.changed_at
                FROM biz.task_transition t
                JOIN biz.task k ON k.tenant_id = t.tenant_id AND k.id = t.task_id
                WHERE t.tenant_id = ? AND k.deleted = false
                  AND t.changed_at >= ? AND t.changed_at < ?
                  AND (k.assignee_id = ? OR k.creator_id = ? OR EXISTS (
                        SELECT 1 FROM biz.task_participant p
                        WHERE p.tenant_id = k.tenant_id AND p.task_id = k.id AND p.user_id = ?
                  ))
                  AND %s
                ORDER BY t.changed_at, t.id
                """.formatted(filter.sql());
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        args.add(Timestamp.from(from));
        args.add(Timestamp.from(to));
        args.add(actorId);
        args.add(actorId);
        args.add(actorId);
        args.addAll(filter.args());
        return jdbc.query(sql, (rs, n) -> new TransitionActivity(
                rs.getLong("task_id"),
                rs.getString("title"),
                rs.getString("from_status"),
                rs.getString("to_status"),
                rs.getString("action"),
                rs.getTimestamp("changed_at").toInstant()), args.toArray());
    }

    public List<WorklogActivity> worklogs(long tenantId, long userId, LocalDate date) {
        return jdbc.query(
                """
                SELECT i.task_id, i.content, i.hours
                FROM biz.daily_report r
                JOIN biz.daily_report_item i ON i.tenant_id = r.tenant_id AND i.report_id = r.id
                WHERE r.tenant_id = ? AND r.user_id = ? AND r.report_date = ?
                ORDER BY i.id
                """,
                (rs, n) -> new WorklogActivity(
                        (Long) rs.getObject("task_id"),
                        rs.getString("content"),
                        rs.getBigDecimal("hours")),
                tenantId, userId, Date.valueOf(date));
    }

    public String yesterdayPlan(long tenantId, long userId, LocalDate date) {
        List<String> rows = jdbc.query(
                """
                SELECT tomorrow_plan FROM biz.daily_report
                WHERE tenant_id = ? AND user_id = ? AND report_date = ?
                """,
                (rs, n) -> rs.getString(1),
                tenantId, userId, Date.valueOf(date));
        String plan = rows.stream().findFirst().orElse(null);
        return plan == null ? "" : plan;
    }

    public List<OpenTask> openTasks(
            long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        Filter filter = visibleInvolved(tenantId, scope, actorId, deptIds);
        String sql = """
                SELECT k.id, k.title, k.due_date
                FROM biz.task k
                WHERE k.deleted = false
                  AND k.assignee_id = ?
                  AND k.status IN ('TODO', 'IN_PROGRESS', 'PENDING_ACCEPT')
                  AND %s
                ORDER BY k.due_date, k.id
                LIMIT 10
                """.formatted(filter.sql());
        List<Object> args = new ArrayList<>();
        args.add(actorId);
        args.addAll(filter.args());
        return jdbc.query(sql, (rs, n) -> new OpenTask(
                rs.getLong("id"),
                rs.getString("title"),
                rs.getDate("due_date").toLocalDate()), args.toArray());
    }

    private Filter visibleInvolved(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        StringBuilder sql = new StringBuilder("k.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        switch (scope) {
            case ALL -> {
                return new Filter(sql.toString(), args);
            }
            case SELF -> {
                sql.append("""
                         AND (k.assignee_id = ? OR k.creator_id = ? OR EXISTS (
                            SELECT 1 FROM biz.task_participant p
                            WHERE p.tenant_id = k.tenant_id AND p.task_id = k.id AND p.user_id = ?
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
                    sql.append("k.dept_id IN (");
                    sql.append(String.join(",", deptIds.stream().map(id -> "?").toList()));
                    sql.append(") OR ");
                    args.addAll(deptIds);
                }
                sql.append("""
                        k.assignee_id = ? OR k.creator_id = ? OR EXISTS (
                            SELECT 1 FROM biz.task_participant p
                            WHERE p.tenant_id = k.tenant_id AND p.task_id = k.id AND p.user_id = ?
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

    public record TransitionActivity(
            long taskId, String title, String fromStatus, String toStatus, String action, Instant changedAt) {
    }

    public record WorklogActivity(Long taskId, String content, BigDecimal hours) {
    }

    public record OpenTask(long id, String title, LocalDate dueDate) {
    }

    private record Filter(String sql, List<Object> args) {
    }
}
