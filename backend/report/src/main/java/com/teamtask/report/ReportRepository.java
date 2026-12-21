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
import java.util.Optional;

@Repository
@Transactional
public class ReportRepository {

    private final JdbcTemplate jdbc;

    public ReportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insert(
            long tenantId,
            long id,
            long userId,
            long deptId,
            LocalDate reportDate,
            String status,
            String problems,
            String tomorrowPlan,
            String source,
            Long aiDraftId) {
        jdbc.update(
                """
                INSERT INTO biz.daily_report (
                    tenant_id, id, user_id, dept_id, report_date, status, problems, tomorrow_plan, source, ai_draft_id
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """,
                tenantId, id, userId, deptId, Date.valueOf(reportDate), status, problems, tomorrowPlan, source, aiDraftId);
    }

    public Optional<ReportRow> find(long tenantId, long id) {
        List<ReportRow> rows = jdbc.query(
                """
                SELECT id, tenant_id, user_id, dept_id, report_date, status, problems, tomorrow_plan, is_late,
                       submitted_at, reviewed_at, reviewer_id, review_comment, return_reason, source, ai_draft_id, version
                FROM biz.daily_report
                WHERE tenant_id = ? AND id = ?
                """,
                (rs, n) -> map(rs),
                tenantId, id);
        return rows.stream().findFirst();
    }

    public Optional<ReportRow> findByUserDate(long tenantId, long userId, LocalDate date) {
        List<ReportRow> rows = jdbc.query(
                """
                SELECT id, tenant_id, user_id, dept_id, report_date, status, problems, tomorrow_plan, is_late,
                       submitted_at, reviewed_at, reviewer_id, review_comment, return_reason, source, ai_draft_id, version
                FROM biz.daily_report
                WHERE tenant_id = ? AND user_id = ? AND report_date = ?
                """,
                (rs, n) -> map(rs),
                tenantId, userId, Date.valueOf(date));
        return rows.stream().findFirst();
    }

    public List<ReportRow> list(
            long tenantId, DataScope scope, long actorId, List<Long> deptIds, int offset, int limit) {
        Filter filter = filter(tenantId, scope, actorId, deptIds);
        String sql = """
                SELECT id, tenant_id, user_id, dept_id, report_date, status, problems, tomorrow_plan, is_late,
                       submitted_at, reviewed_at, reviewer_id, review_comment, return_reason, source, ai_draft_id, version
                FROM biz.daily_report r
                WHERE %s
                ORDER BY r.report_date DESC, r.id DESC
                LIMIT ? OFFSET ?
                """.formatted(filter.sql());
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql, (rs, n) -> map(rs), args.toArray());
    }

    public long count(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        Filter filter = filter(tenantId, scope, actorId, deptIds);
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM biz.daily_report r WHERE " + filter.sql(),
                Long.class,
                filter.args().toArray());
        return total == null ? 0 : total;
    }

    public boolean visible(DataScope scope, long actorId, List<Long> deptIds, ReportRow row) {
        return switch (scope) {
            case ALL -> true;
            case SELF -> row.userId() == actorId;
            case DEPT_AND_SUB -> deptIds.contains(row.deptId()) || row.userId() == actorId;
        };
    }

    public void replaceItems(long tenantId, long reportId, List<ItemRow> items) {
        jdbc.update("DELETE FROM biz.daily_report_item WHERE tenant_id = ? AND report_id = ?", tenantId, reportId);
        for (ItemRow item : items) {
            jdbc.update(
                    """
                    INSERT INTO biz.daily_report_item (tenant_id, id, report_id, task_id, content, hours)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """,
                    tenantId, item.id(), reportId, item.taskId(), item.content(), item.hours());
        }
    }

    public List<ItemRow> items(long tenantId, long reportId) {
        return jdbc.query(
                """
                SELECT id, task_id, content, hours
                FROM biz.daily_report_item
                WHERE tenant_id = ? AND report_id = ?
                ORDER BY id
                """,
                (rs, n) -> new ItemRow(
                        rs.getLong("id"),
                        (Long) rs.getObject("task_id"),
                        rs.getString("content"),
                        rs.getBigDecimal("hours")),
                tenantId, reportId);
    }

    public int updateDraft(long tenantId, long id, String problems, String tomorrowPlan, String source, Long aiDraftId) {
        return jdbc.update(
                """
                UPDATE biz.daily_report
                SET problems = ?, tomorrow_plan = ?, source = ?, ai_draft_id = ?, version = version + 1
                WHERE tenant_id = ? AND id = ? AND status IN ('DRAFT', 'RETURNED')
                """,
                problems, tomorrowPlan, source, aiDraftId, tenantId, id);
    }

    public int submit(long tenantId, long id, boolean late, Instant submittedAt) {
        return jdbc.update(
                """
                UPDATE biz.daily_report
                SET status = 'SUBMITTED', is_late = ?, submitted_at = ?, return_reason = NULL, version = version + 1
                WHERE tenant_id = ? AND id = ? AND status IN ('DRAFT', 'RETURNED')
                """,
                late, Timestamp.from(submittedAt), tenantId, id);
    }

    public int review(long tenantId, long id, long reviewerId, String comment, Instant reviewedAt) {
        return jdbc.update(
                """
                UPDATE biz.daily_report
                SET reviewed_at = ?, reviewer_id = ?, review_comment = ?, version = version + 1
                WHERE tenant_id = ? AND id = ? AND status = 'SUBMITTED'
                """,
                Timestamp.from(reviewedAt), reviewerId, comment, tenantId, id);
    }

    public int sendBack(long tenantId, long id, String reason) {
        return jdbc.update(
                """
                UPDATE biz.daily_report
                SET status = 'RETURNED', return_reason = ?, submitted_at = NULL, is_late = false,
                    reviewed_at = NULL, reviewer_id = NULL, review_comment = NULL, version = version + 1
                WHERE tenant_id = ? AND id = ? AND status = 'SUBMITTED'
                """,
                reason, tenantId, id);
    }

    public record ReportRow(
            long id,
            long tenantId,
            long userId,
            long deptId,
            LocalDate reportDate,
            String status,
            String problems,
            String tomorrowPlan,
            boolean late,
            Instant submittedAt,
            Instant reviewedAt,
            Long reviewerId,
            String reviewComment,
            String returnReason,
            String source,
            Long aiDraftId,
            int version
    ) {
    }

    public record ItemRow(long id, Long taskId, String content, BigDecimal hours) {
    }

    private static ReportRow map(java.sql.ResultSet rs) throws java.sql.SQLException {
        Timestamp submitted = rs.getTimestamp("submitted_at");
        Timestamp reviewed = rs.getTimestamp("reviewed_at");
        return new ReportRow(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getLong("user_id"),
                rs.getLong("dept_id"),
                rs.getDate("report_date").toLocalDate(),
                rs.getString("status"),
                rs.getString("problems"),
                rs.getString("tomorrow_plan"),
                rs.getBoolean("is_late"),
                submitted == null ? null : submitted.toInstant(),
                reviewed == null ? null : reviewed.toInstant(),
                (Long) rs.getObject("reviewer_id"),
                rs.getString("review_comment"),
                rs.getString("return_reason"),
                rs.getString("source"),
                (Long) rs.getObject("ai_draft_id"),
                rs.getInt("version"));
    }

    private static Filter filter(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        StringBuilder sql = new StringBuilder("r.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        switch (scope) {
            case ALL -> {
                return new Filter(sql.toString(), args);
            }
            case SELF -> {
                sql.append(" AND r.user_id = ?");
                args.add(actorId);
                return new Filter(sql.toString(), args);
            }
            case DEPT_AND_SUB -> {
                if (deptIds == null || deptIds.isEmpty()) {
                    sql.append(" AND r.user_id = ?");
                    args.add(actorId);
                    return new Filter(sql.toString(), args);
                }
                sql.append(" AND (r.dept_id IN (");
                sql.append(String.join(",", deptIds.stream().map(id -> "?").toList()));
                sql.append(") OR r.user_id = ?)");
                args.addAll(deptIds);
                args.add(actorId);
                return new Filter(sql.toString(), args);
            }
        }
        return new Filter(sql.toString(), args);
    }

    private record Filter(String sql, List<Object> args) {
    }
}
