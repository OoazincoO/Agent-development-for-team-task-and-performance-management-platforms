package com.teamtask.stats;

import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.security.DataScope;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.org.DeptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class StatsService {

    private final StatsRepository stats;
    private final DeptRepository depts;
    private final AuditSink audit;

    public StatsService(StatsRepository stats, DeptRepository depts, AuditSink audit) {
        this.stats = stats;
        this.depts = depts;
        this.audit = audit;
    }

    @Transactional
    public EfficiencyOverviewResponse efficiencyOverview(
            TeamPrincipal actor, LocalDate from, LocalDate to, String dueBasis) {
        requireTaskRead(actor);
        StatsWindows.Window window = StatsWindows.resolve(from, to);
        String basis = StatsWindows.dueBasis(dueBasis);
        List<Long> deptIds = visibleDeptIds(actor);
        List<StatsRows.TaskStatRow> tasks = stats.listVisibleTasks(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        List<StatsRows.DueChangeStatRow> changes = stats.listVisibleDueChanges(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        return EfficiencyCalculator.overview(
                tasks, changes, window, basis, Instant.now(), LocalDate.now(StatsWindows.ZONE));
    }

    @Transactional
    public EfficiencyTrendsResponse efficiencyTrends(
            TeamPrincipal actor, LocalDate from, LocalDate to, String grain, String dueBasis) {
        requireTaskRead(actor);
        StatsWindows.Window window = StatsWindows.resolve(from, to);
        String resolvedGrain = StatsWindows.grain(grain, false);
        String basis = StatsWindows.dueBasis(dueBasis);
        List<Long> deptIds = visibleDeptIds(actor);
        List<StatsRows.TaskStatRow> tasks = stats.listVisibleTasks(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        List<StatsRows.DueChangeStatRow> changes = stats.listVisibleDueChanges(
                actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        Instant asOf = Instant.now();
        LocalDate today = LocalDate.now(StatsWindows.ZONE);
        List<EfficiencyTrendPoint> points = new ArrayList<>();
        for (StatsWindows.Window bucket : StatsWindows.buckets(window, resolvedGrain)) {
            EfficiencyOverviewResponse overview = EfficiencyCalculator.overview(
                    tasks, changes, bucket, basis, asOf, today);
            points.add(new EfficiencyTrendPoint(
                    bucket.from().toString(),
                    bucket.to().toString(),
                    overview.completion(),
                    overview.delay(),
                    overview.deadlineChanges(),
                    overview.leadTime(),
                    overview.cycleTime()));
        }
        return new EfficiencyTrendsResponse(
                window.from().toString(), window.to().toString(), resolvedGrain, basis, points);
    }

    @Transactional
    public AiOverviewResponse aiOverview(TeamPrincipal actor, LocalDate from, LocalDate to) {
        requireAiScope(actor);
        StatsWindows.Window window = StatsWindows.resolve(from, to);
        List<Long> deptIds = visibleDeptIds(actor);
        List<StatsRows.LlmUsageStatRow> usage = stats.listLlmUsage(
                actor.tenantId(), actor.dataScope(), deptIds, window.startInclusive(), window.endExclusive());
        List<StatsRows.AiTraceStatRow> traces = stats.listAiTraces(
                actor.tenantId(), actor.dataScope(), deptIds, window.startInclusive(), window.endExclusive());
        audit.record(success(actor, "STATS_AI_READ", Map.of("from", window.from().toString(), "to", window.to().toString())));
        return AiCalculator.overview(window, usage, traces);
    }

    @Transactional
    public AiTrendsResponse aiTrends(TeamPrincipal actor, LocalDate from, LocalDate to, String grain) {
        requireAiScope(actor);
        StatsWindows.Window window = StatsWindows.resolve(from, to);
        String resolvedGrain = StatsWindows.grain(grain, true);
        List<Long> deptIds = visibleDeptIds(actor);
        List<StatsRows.LlmUsageStatRow> usage = stats.listLlmUsage(
                actor.tenantId(), actor.dataScope(), deptIds, window.startInclusive(), window.endExclusive());
        List<StatsRows.AiTraceStatRow> traces = stats.listAiTraces(
                actor.tenantId(), actor.dataScope(), deptIds, window.startInclusive(), window.endExclusive());
        List<AiTrendPoint> points = new ArrayList<>();
        for (StatsWindows.Window bucket : StatsWindows.buckets(window, resolvedGrain)) {
            points.add(AiCalculator.trend(
                    bucket,
                    AiCalculator.inWindow(usage, bucket),
                    AiCalculator.tracesInWindow(traces, bucket)));
        }
        audit.record(success(actor, "STATS_AI_TRENDS_READ", Map.of(
                "from", window.from().toString(),
                "to", window.to().toString(),
                "grain", resolvedGrain)));
        return new AiTrendsResponse(window.from().toString(), window.to().toString(), resolvedGrain, points);
    }

    private void requireTaskRead(TeamPrincipal actor) {
        if (!actor.hasPermission(Permissions.TASK_READ)) {
            audit.recordInNewTransaction(denied(actor, "STATS_EFFICIENCY_READ", "missing_permission"));
            throw ApiException.forbidden("没有权限");
        }
    }

    private void requireAiScope(TeamPrincipal actor) {
        if (actor.dataScope() == DataScope.SELF) {
            audit.recordInNewTransaction(denied(actor, "STATS_AI_READ", "personal_cost_hidden"));
            throw ApiException.forbidden("不展示个人 AI 成本");
        }
        if (actor.dataScope() != DataScope.ALL && actor.dataScope() != DataScope.DEPT_AND_SUB) {
            audit.recordInNewTransaction(denied(actor, "STATS_AI_READ", "missing_scope"));
            throw ApiException.forbidden("没有权限");
        }
    }

    private List<Long> visibleDeptIds(TeamPrincipal actor) {
        if (actor.dataScope() != DataScope.DEPT_AND_SUB) {
            return List.of();
        }
        return depts.descendantIds(actor.tenantId(), actor.deptId());
    }

    private static AuditRecord success(TeamPrincipal actor, String action, Map<String, Object> detail) {
        return new AuditRecord(
                actor.tenantId(), actor.userId(), action, "stats", null,
                "SUCCESS", actor.dataScope().name(), detail, null);
    }

    private static AuditRecord denied(TeamPrincipal actor, String action, String reason) {
        return new AuditRecord(
                actor.tenantId(), actor.userId(), action, "stats", null,
                "DENIED", actor.dataScope().name(), Map.of("reason", reason), null);
    }
}
