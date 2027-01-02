package com.teamtask.task;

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
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
@Transactional
public class TaskRepository {

    private static final String TASK_COLUMNS = """
            id, tenant_id, parent_id, title, description, status, priority, assignee_id, dept_id, creator_id,
            due_date, baseline_due_date, estimate_hours, blocked, blocked_reason, close_reason, rework_count,
            is_leaf, is_backfill, source, ai_draft_id, created_at, first_in_progress_at, last_submitted_at,
            accepted_submitted_at, completed_at, closed_at, version, deleted
            """;

    private final JdbcTemplate jdbc;

    public TaskRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(TaskRow row) {
        jdbc.update(
                """
                INSERT INTO biz.task (
                    tenant_id, id, parent_id, title, description, status, priority, assignee_id, dept_id, creator_id,
                    due_date, baseline_due_date, estimate_hours, blocked, blocked_reason, close_reason, rework_count,
                    is_leaf, is_backfill, source, ai_draft_id, version, deleted, search_tsv
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, false,
                    to_tsvector('simple', coalesce(?, '') || ' ' || coalesce(?, '')))
                """,
                row.tenantId(), row.id(), row.parentId(), row.title(), row.description(), row.status(), row.priority(),
                row.assigneeId(), row.deptId(), row.creatorId(), Date.valueOf(row.dueDate()),
                row.baselineDueDate() == null ? null : Date.valueOf(row.baselineDueDate()),
                row.estimateHours(), row.blocked(), row.blockedReason(), row.closeReason(), row.reworkCount(),
                row.leaf(), row.backfill(), row.source(), row.aiDraftId(), row.version(),
                row.title(), row.description());
    }

    public void updateAiTrace(long tenantId, long taskId, String aiTraceId) {
        jdbc.update(
                "UPDATE biz.task SET ai_trace_id = ? WHERE tenant_id = ? AND id = ? AND deleted = false",
                aiTraceId, tenantId, taskId);
    }

    public Long lastTransitionOperator(long tenantId, long taskId) {
        List<Long> rows = jdbc.query(
                """
                SELECT operator_id FROM biz.task_transition
                WHERE tenant_id = ? AND task_id = ?
                ORDER BY changed_at DESC, id DESC
                LIMIT 1
                """,
                (rs, n) -> rs.getLong(1),
                tenantId, taskId);
        return rows.stream().findFirst().orElse(null);
    }

    public int transitionCount(long tenantId, long taskId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*)::int FROM biz.task_transition WHERE tenant_id = ? AND task_id = ?",
                Integer.class, tenantId, taskId);
        return count == null ? 0 : count;
    }

    public Optional<TaskRow> find(long tenantId, long taskId) {
        List<TaskRow> rows = jdbc.query(
                "SELECT " + TASK_COLUMNS + " FROM biz.task WHERE tenant_id = ? AND id = ? AND deleted = false",
                (rs, n) -> map(rs),
                tenantId, taskId);
        return rows.stream().findFirst();
    }

    public Optional<TaskRow> lock(long tenantId, long taskId) {
        List<TaskRow> rows = jdbc.query(
                "SELECT " + TASK_COLUMNS + " FROM biz.task WHERE tenant_id = ? AND id = ? AND deleted = false FOR UPDATE",
                (rs, n) -> map(rs),
                tenantId, taskId);
        return rows.stream().findFirst();
    }

    public List<TaskRow> listVisible(
            long tenantId,
            DataScope scope,
            long actorId,
            List<Long> deptIds,
            String status,
            Long assigneeId,
            String priority,
            LocalDate dueFrom,
            LocalDate dueTo,
            Boolean overdue,
            Boolean blocked,
            int offset,
            int limit) {
        Filter filter = visibleFilter(tenantId, scope, actorId, deptIds);
        StringBuilder sql = new StringBuilder("SELECT " + TASK_COLUMNS + " FROM biz.task t WHERE t.deleted = false AND ");
        sql.append(filter.sql());
        List<Object> args = new ArrayList<>(filter.args());
        appendListFilters(sql, args, status, assigneeId, priority, dueFrom, dueTo, overdue, blocked);
        sql.append(" ORDER BY t.id LIMIT ? OFFSET ?");
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql.toString(), (rs, n) -> map(rs), args.toArray());
    }

    public long countVisible(
            long tenantId,
            DataScope scope,
            long actorId,
            List<Long> deptIds,
            String status,
            Long assigneeId,
            String priority,
            LocalDate dueFrom,
            LocalDate dueTo,
            Boolean overdue,
            Boolean blocked) {
        Filter filter = visibleFilter(tenantId, scope, actorId, deptIds);
        StringBuilder sql = new StringBuilder("SELECT count(*) FROM biz.task t WHERE t.deleted = false AND ");
        sql.append(filter.sql());
        List<Object> args = new ArrayList<>(filter.args());
        appendListFilters(sql, args, status, assigneeId, priority, dueFrom, dueTo, overdue, blocked);
        Long total = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return total == null ? 0 : total;
    }

    public List<TaskRow> listBoard(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        Filter filter = visibleFilter(tenantId, scope, actorId, deptIds);
        String sql = "SELECT " + TASK_COLUMNS + " FROM biz.task t WHERE t.deleted = false AND " + filter.sql()
                + " ORDER BY t.id";
        return jdbc.query(sql, (rs, n) -> map(rs), filter.args().toArray());
    }

    public boolean visible(long tenantId, DataScope scope, long actorId, List<Long> deptIds, TaskRow task) {
        return switch (scope) {
            case ALL -> true;
            case SELF -> involved(tenantId, actorId, task);
            case DEPT_AND_SUB -> deptIds.contains(task.deptId()) || involved(tenantId, actorId, task);
        };
    }

    public boolean involved(long tenantId, long actorId, TaskRow task) {
        if (task.assigneeId() == actorId || task.creatorId() == actorId) {
            return true;
        }
        Integer count = jdbc.queryForObject(
                """
                SELECT count(*)::int FROM biz.task_participant
                WHERE tenant_id = ? AND task_id = ? AND user_id = ?
                """,
                Integer.class, tenantId, task.id(), actorId);
        return count != null && count > 0;
    }

    public int updateVersioned(long tenantId, long taskId, int expectedVersion, String sqlSet, Object... extra) {
        List<Object> args = new ArrayList<>();
        for (Object value : extra) {
            args.add(value);
        }
        args.add(tenantId);
        args.add(taskId);
        args.add(expectedVersion);
        return jdbc.update(
                "UPDATE biz.task SET " + sqlSet + ", version = version + 1 WHERE tenant_id = ? AND id = ? AND version = ? AND deleted = false",
                args.toArray());
    }

    public void markParentNotLeaf(long tenantId, long parentId) {
        jdbc.update(
                "UPDATE biz.task SET is_leaf = false WHERE tenant_id = ? AND id = ? AND deleted = false",
                tenantId, parentId);
    }

    public void refreshLeaf(long tenantId, long parentId) {
        jdbc.update(
                """
                UPDATE biz.task SET is_leaf = NOT EXISTS (
                    SELECT 1 FROM biz.task c
                    WHERE c.tenant_id = biz.task.tenant_id AND c.parent_id = biz.task.id AND c.deleted = false
                )
                WHERE tenant_id = ? AND id = ?
                """,
                tenantId, parentId);
    }

    public List<TaskRow> children(long tenantId, long parentId) {
        return jdbc.query(
                "SELECT " + TASK_COLUMNS + " FROM biz.task WHERE tenant_id = ? AND parent_id = ? AND deleted = false",
                (rs, n) -> map(rs),
                tenantId, parentId);
    }

    public void replaceParticipants(long tenantId, long taskId, List<Long> userIds) {
        jdbc.update("DELETE FROM biz.task_participant WHERE tenant_id = ? AND task_id = ?", tenantId, taskId);
        for (Long userId : userIds) {
            jdbc.update(
                    "INSERT INTO biz.task_participant (tenant_id, task_id, user_id) VALUES (?, ?, ?)",
                    tenantId, taskId, userId);
        }
    }

    public void replaceDependencies(long tenantId, long taskId, List<Long> dependsOn) {
        jdbc.update("DELETE FROM biz.task_dependency WHERE tenant_id = ? AND task_id = ?", tenantId, taskId);
        for (Long dep : dependsOn) {
            jdbc.update(
                    """
                    INSERT INTO biz.task_dependency (tenant_id, task_id, depends_on_task_id)
                    VALUES (?, ?, ?)
                    """,
                    tenantId, taskId, dep);
        }
    }

    public void insertTransition(
            long tenantId,
            long id,
            long taskId,
            String fromStatus,
            String toStatus,
            String action,
            long operatorId,
            String agentId,
            String reason,
            String closeReason,
            long assigneeId,
            long deptId,
            String traceId) {
        jdbc.update(
                """
                INSERT INTO biz.task_transition (
                    tenant_id, id, task_id, from_status, to_status, action, operator_id, agent_id,
                    reason, close_reason, assignee_id, dept_id, trace_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tenantId, id, taskId, fromStatus, toStatus, action, operatorId, agentId,
                reason, closeReason, assigneeId, deptId, traceId);
    }

    public String lastReason(long tenantId, long taskId) {
        List<String> rows = jdbc.query(
                """
                SELECT reason FROM biz.task_transition
                WHERE tenant_id = ? AND task_id = ? AND action IN ('reject', 'reopen')
                ORDER BY changed_at DESC, id DESC
                LIMIT 1
                """,
                (rs, n) -> rs.getString(1),
                tenantId, taskId);
        return rows.stream().findFirst().orElse(null);
    }

    public String userName(long tenantId, long userId) {
        List<String> rows = jdbc.query(
                "SELECT name FROM biz.sys_user WHERE tenant_id = ? AND id = ?",
                (rs, n) -> rs.getString(1),
                tenantId, userId);
        return rows.stream().findFirst().orElse("未知");
    }

    public Long userDept(long tenantId, long userId) {
        List<Long> rows = jdbc.query(
                "SELECT dept_id FROM biz.sys_user WHERE tenant_id = ? AND id = ? AND status = 1",
                (rs, n) -> rs.getLong(1),
                tenantId, userId);
        return rows.stream().findFirst().orElse(null);
    }

    public String deptName(long tenantId, long deptId) {
        List<String> rows = jdbc.query(
                "SELECT name FROM biz.org_dept WHERE tenant_id = ? AND id = ?",
                (rs, n) -> rs.getString(1),
                tenantId, deptId);
        return rows.stream().findFirst().orElse("");
    }

    public void insertDueChange(
            long tenantId,
            long id,
            long taskId,
            LocalDate oldDue,
            LocalDate newDue,
            String reasonType,
            String reason,
            long applicantId,
            Long approverId,
            String status,
            boolean resetsBaseline,
            Instant decidedAt,
            String traceId) {
        jdbc.update(
                """
                INSERT INTO biz.task_due_change (
                    tenant_id, id, task_id, old_due_date, new_due_date, reason_type, reason,
                    applicant_id, approver_id, status, resets_baseline, decided_at, trace_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tenantId, id, taskId, Date.valueOf(oldDue), Date.valueOf(newDue), reasonType, reason,
                applicantId, approverId, status, resetsBaseline,
                decidedAt == null ? null : Timestamp.from(decidedAt), traceId);
    }

    public Optional<DueChangeRow> findDueChange(long tenantId, long id) {
        List<DueChangeRow> rows = jdbc.query(
                """
                SELECT id, tenant_id, task_id, old_due_date, new_due_date, reason_type, reason,
                       applicant_id, approver_id, status, resets_baseline
                FROM biz.task_due_change
                WHERE tenant_id = ? AND id = ?
                """,
                (rs, n) -> new DueChangeRow(
                        rs.getLong("id"),
                        rs.getLong("tenant_id"),
                        rs.getLong("task_id"),
                        rs.getDate("old_due_date").toLocalDate(),
                        rs.getDate("new_due_date").toLocalDate(),
                        rs.getString("reason_type"),
                        rs.getString("reason"),
                        rs.getLong("applicant_id"),
                        (Long) rs.getObject("approver_id"),
                        rs.getString("status"),
                        rs.getBoolean("resets_baseline")),
                tenantId, id);
        return rows.stream().findFirst();
    }

    public int decideDueChange(long tenantId, long id, String status, long approverId, boolean resetsBaseline) {
        return jdbc.update(
                """
                UPDATE biz.task_due_change
                SET status = ?, approver_id = ?, resets_baseline = ?, decided_at = now()
                WHERE tenant_id = ? AND id = ? AND status = 'PENDING'
                """,
                status, approverId, resetsBaseline, tenantId, id);
    }

    public record DueChangeRow(
            long id,
            long tenantId,
            long taskId,
            LocalDate oldDueDate,
            LocalDate newDueDate,
            String reasonType,
            String reason,
            long applicantId,
            Long approverId,
            String status,
            boolean resetsBaseline
    ) {
    }

    private static void appendListFilters(
            StringBuilder sql,
            List<Object> args,
            String status,
            Long assigneeId,
            String priority,
            LocalDate dueFrom,
            LocalDate dueTo,
            Boolean overdue,
            Boolean blocked) {
        if (status != null && !status.isBlank()) {
            sql.append(" AND t.status = ?");
            args.add(status);
        }
        if (assigneeId != null) {
            sql.append(" AND t.assignee_id = ?");
            args.add(assigneeId);
        }
        if (priority != null && !priority.isBlank()) {
            sql.append(" AND t.priority = ?");
            args.add(priority);
        }
        if (dueFrom != null) {
            sql.append(" AND t.due_date >= ?");
            args.add(Date.valueOf(dueFrom));
        }
        if (dueTo != null) {
            sql.append(" AND t.due_date <= ?");
            args.add(Date.valueOf(dueTo));
        }
        if (Boolean.TRUE.equals(overdue)) {
            sql.append(" AND t.due_date < CURRENT_DATE AND t.status IN ('TODO', 'IN_PROGRESS', 'PENDING_ACCEPT')");
        }
        if (blocked != null) {
            sql.append(" AND t.blocked = ?");
            args.add(blocked);
        }
    }

    private Filter visibleFilter(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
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

    private static TaskRow map(ResultSet rs) throws SQLException {
        Date baseline = rs.getDate("baseline_due_date");
        Timestamp first = rs.getTimestamp("first_in_progress_at");
        Timestamp lastSubmit = rs.getTimestamp("last_submitted_at");
        Timestamp accepted = rs.getTimestamp("accepted_submitted_at");
        Timestamp completed = rs.getTimestamp("completed_at");
        Timestamp closed = rs.getTimestamp("closed_at");
        BigDecimal hours = rs.getBigDecimal("estimate_hours");
        return new TaskRow(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                (Long) rs.getObject("parent_id"),
                rs.getString("title"),
                rs.getString("description"),
                rs.getString("status"),
                rs.getString("priority"),
                rs.getLong("assignee_id"),
                rs.getLong("dept_id"),
                rs.getLong("creator_id"),
                rs.getDate("due_date").toLocalDate(),
                baseline == null ? null : baseline.toLocalDate(),
                hours,
                rs.getBoolean("blocked"),
                rs.getString("blocked_reason"),
                rs.getString("close_reason"),
                rs.getInt("rework_count"),
                rs.getBoolean("is_leaf"),
                rs.getBoolean("is_backfill"),
                rs.getString("source"),
                (Long) rs.getObject("ai_draft_id"),
                rs.getTimestamp("created_at").toInstant(),
                first == null ? null : first.toInstant(),
                lastSubmit == null ? null : lastSubmit.toInstant(),
                accepted == null ? null : accepted.toInstant(),
                completed == null ? null : completed.toInstant(),
                closed == null ? null : closed.toInstant(),
                rs.getInt("version"),
                rs.getBoolean("deleted"));
    }

    private record Filter(String sql, List<Object> args) {
    }
}
