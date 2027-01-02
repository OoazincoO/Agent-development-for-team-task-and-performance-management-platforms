package com.teamtask.report;

import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.security.DataScope;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.org.DeptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class DayActivityService {

    static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final DayActivityRepository activities;
    private final DeptRepository depts;
    private final AuditSink audit;

    public DayActivityService(DayActivityRepository activities, DeptRepository depts, AuditSink audit) {
        this.activities = activities;
        this.depts = depts;
        this.audit = audit;
    }

    @Transactional
    public DayActivityResponse dayActivity(TeamPrincipal actor, LocalDate date) {
        requirePermission(actor, Permissions.REPORT_READ, "REPORT_READ");
        LocalDate day = date == null ? LocalDate.now(BUSINESS_ZONE) : date;
        var from = day.atStartOfDay(BUSINESS_ZONE).toInstant();
        var to = day.plusDays(1).atStartOfDay(BUSINESS_ZONE).toInstant();
        List<Long> deptIds = visibleDeptIds(actor);
        List<DayActivityResponse.ActivityItem> items = new ArrayList<>();
        int seq = 1;
        for (DayActivityRepository.TransitionActivity row : activities.transitions(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds, from, to)) {
            items.add(new DayActivityResponse.ActivityItem(
                    "A" + seq++,
                    "status",
                    "T-" + row.taskId(),
                    statusText(row),
                    null));
        }
        for (DayActivityRepository.WorklogActivity row : activities.worklogs(actor.tenantId(), actor.userId(), day)) {
            items.add(new DayActivityResponse.ActivityItem(
                    "A" + seq++,
                    "worklog",
                    row.taskId() == null ? "" : "T-" + row.taskId(),
                    row.content() == null || row.content().isBlank() ? "登记工时" : row.content(),
                    row.hours()));
        }
        List<DayActivityResponse.OpenTaskItem> open = activities.openTasks(
                        actor.tenantId(), actor.dataScope(), actor.userId(), deptIds)
                .stream()
                .map(task -> new DayActivityResponse.OpenTaskItem(
                        "T-" + task.id(), task.title(), task.dueDate().toString()))
                .toList();
        String yesterday = activities.yesterdayPlan(actor.tenantId(), actor.userId(), day.minusDays(1));
        audit.record(new AuditRecord(
                actor.tenantId(), actor.userId(), "DAY_ACTIVITY_READ", "daily_report", day.toString(),
                "SUCCESS", actor.dataScope().name(), Map.of("activity_count", items.size()), null));
        return new DayActivityResponse(day.toString(), items, yesterday, open);
    }

    private static String statusText(DayActivityRepository.TransitionActivity row) {
        String title = row.title() == null ? "" : row.title();
        if (row.fromStatus() == null || row.fromStatus().isBlank()) {
            return "创建任务 " + title;
        }
        return "状态 " + label(row.fromStatus()) + "到" + label(row.toStatus()) + "：" + title;
    }

    private static String label(String status) {
        if (status == null) {
            return "";
        }
        return switch (status) {
            case "TODO" -> "待开始";
            case "IN_PROGRESS" -> "进行中";
            case "PENDING_ACCEPT" -> "待验收";
            case "DONE" -> "已完成";
            case "CLOSED" -> "已关闭";
            default -> status;
        };
    }

    private void requirePermission(TeamPrincipal actor, String permission, String action) {
        if (!actor.hasPermission(permission)) {
            audit.recordInNewTransaction(new AuditRecord(
                    actor.tenantId(), actor.userId(), action, "daily_report", null,
                    "DENIED", actor.dataScope().name(), Map.of("reason", "missing_permission"), null));
            throw ApiException.forbidden("没有权限");
        }
    }

    private List<Long> visibleDeptIds(TeamPrincipal actor) {
        if (actor.dataScope() != DataScope.DEPT_AND_SUB) {
            return List.of();
        }
        return depts.descendantIds(actor.tenantId(), actor.deptId());
    }
}
