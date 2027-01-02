package com.teamtask.report;

import com.fasterxml.jackson.databind.JsonNode;
import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.teamtask.common.outbox.OutboxRecord;
import com.teamtask.common.outbox.OutboxSink;
import com.teamtask.common.security.DataScope;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import com.teamtask.common.web.Pages;
import com.teamtask.common.web.TraceIds;
import com.teamtask.org.DeptRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ReportService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final ReportRepository reports;
    private final DeptRepository depts;
    private final AuditSink audit;
    private final OutboxSink outbox;
    private final SnowflakeIdGenerator ids;

    public ReportService(
            ReportRepository reports,
            DeptRepository depts,
            AuditSink audit,
            OutboxSink outbox,
            SnowflakeIdGenerator ids) {
        this.reports = reports;
        this.depts = depts;
        this.audit = audit;
        this.outbox = outbox;
        this.ids = ids;
    }

    @Transactional
    public PageResponse<ReportResponse> list(TeamPrincipal actor, int page, int size) {
        requirePermission(actor, Permissions.REPORT_READ, "REPORT_READ", null);
        Pages.Window window = Pages.of(page, size);
        List<Long> deptIds = visibleDeptIds(actor);
        List<ReportResponse> items = reports.list(
                        actor.tenantId(), actor.dataScope(), actor.userId(), deptIds, window.offset(), window.size())
                .stream()
                .map(row -> toResponse(actor.tenantId(), row))
                .toList();
        long total = reports.count(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        return new PageResponse<>(items, total);
    }

    @Transactional
    public ReportResponse create(TeamPrincipal actor, ReportWriteRequest request) {
        requirePermission(actor, Permissions.REPORT_WRITE, "REPORT_WRITE", null);
        String source = request.source() == null || request.source().isBlank() ? "MANUAL" : request.source();
        if (!"MANUAL".equals(source) && !"AI_DRAFT".equals(source)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "日报来源不合法");
        }
        Long aiDraftId = parseOptionalId(request.aiDraftId());
        if ("AI_DRAFT".equals(source) && aiDraftId == null) {
            throw ApiException.unprocessable("AI 草稿日报必须带 ai_draft_id");
        }
        ReportRepository.ReportRow existing = reports.findByUserDate(
                actor.tenantId(), actor.userId(), request.reportDate()).orElse(null);
        if (existing != null) {
            if (!"DRAFT".equals(existing.status()) && !"RETURNED".equals(existing.status())) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "当天日报已提交");
            }
            reports.updateDraft(
                    actor.tenantId(), existing.id(), request.problems(), request.tomorrowPlan(), source, aiDraftId);
            reports.replaceItems(actor.tenantId(), existing.id(), toItems(request.items()));
            audit.record(success(actor, "REPORT_UPDATE", existing.id(), Map.of()));
            return toResponse(actor.tenantId(), reports.find(actor.tenantId(), existing.id()).orElseThrow());
        }
        long reportId = ids.next();
        try {
            reports.insert(
                    actor.tenantId(), reportId, actor.userId(), actor.deptId(), request.reportDate(),
                    "DRAFT", request.problems(), request.tomorrowPlan(), source, aiDraftId);
        } catch (DataIntegrityViolationException ex) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "当天日报已存在");
        }
        reports.replaceItems(actor.tenantId(), reportId, toItems(request.items()));
        audit.record(success(actor, "REPORT_CREATE", reportId, Map.of("report_date", request.reportDate().toString())));
        return toResponse(actor.tenantId(), reports.find(actor.tenantId(), reportId).orElseThrow());
    }

    @Transactional
    public ReportResponse saveAiDraft(TeamPrincipal actor, LocalDate date, ReportDraftWriteRequest request) {
        requirePermission(actor, Permissions.REPORT_WRITE, "REPORT_WRITE", date.toString());
        if (request == null) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "请求参数不合法");
        }
        String source = request.source() == null || request.source().isBlank() ? "AI_DRAFT" : request.source();
        if (!"AI_DRAFT".equals(source)) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "日报来源必须是 AI_DRAFT");
        }
        Long aiDraftId = request.aiDraftId();
        if (aiDraftId == null) {
            throw ApiException.unprocessable("AI 草稿日报必须带 aiDraftId");
        }
        MappedDraft mapped = mapDraft(request);
        ReportRepository.ReportRow existing = reports.findByUserDate(actor.tenantId(), actor.userId(), date).orElse(null);
        if (existing != null) {
            if (existing.reviewedAt() != null) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "当天日报已点评，不能覆盖草稿");
            }
            if (!"DRAFT".equals(existing.status()) && !"RETURNED".equals(existing.status())) {
                throw ApiException.conflict(ErrorCode.CONFLICT, "当天日报已提交，不能覆盖草稿");
            }
            reports.updateDraft(
                    actor.tenantId(), existing.id(), mapped.problems(), mapped.tomorrowPlan(), source, aiDraftId);
            reports.replaceItems(actor.tenantId(), existing.id(), mapped.items());
            audit.record(success(actor, "REPORT_UPDATE", existing.id(), Map.of(
                    "source", source, "ai_draft_id", aiDraftId, "report_date", date.toString())));
            return toResponse(actor.tenantId(), reports.find(actor.tenantId(), existing.id()).orElseThrow());
        }
        long reportId = ids.next();
        try {
            reports.insert(
                    actor.tenantId(), reportId, actor.userId(), actor.deptId(), date,
                    "DRAFT", mapped.problems(), mapped.tomorrowPlan(), source, aiDraftId);
        } catch (DataIntegrityViolationException ex) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "当天日报已存在");
        }
        reports.replaceItems(actor.tenantId(), reportId, mapped.items());
        audit.record(success(actor, "REPORT_CREATE", reportId, Map.of(
                "report_date", date.toString(), "source", source, "ai_draft_id", aiDraftId)));
        return toResponse(actor.tenantId(), reports.find(actor.tenantId(), reportId).orElseThrow());
    }

    @Transactional
    public ReportResponse submit(TeamPrincipal actor, long reportId) {
        ReportRepository.ReportRow row = requireVisible(actor, reportId, "REPORT_SUBMIT");
        if (row.userId() != actor.userId()) {
            denyVisible(actor, "REPORT_SUBMIT", reportId, "not_owner");
            throw ApiException.forbidden("只有本人能提交日报");
        }
        if (!"DRAFT".equals(row.status()) && !"RETURNED".equals(row.status())) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "日报当前状态不能提交");
        }
        Instant now = Instant.now();
        boolean late = isLate(row.reportDate(), now);
        int updated = reports.submit(actor.tenantId(), reportId, late, now);
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "日报当前状态不能提交");
        }
        ReportRepository.ReportRow submitted = reports.find(actor.tenantId(), reportId).orElseThrow();
        BigDecimal hours = hoursTotal(actor.tenantId(), reportId);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("report_date", submitted.reportDate().toString());
        payload.put("submitted_at", submitted.submittedAt().toString());
        payload.put("source", submitted.source());
        payload.put("hours_total", hours);
        outbox.append(new OutboxRecord(
                actor.tenantId(), "daily_report", reportId, "report.submitted", payload, traceparent()));
        audit.record(success(actor, "REPORT_SUBMIT", reportId, Map.of("is_late", late)));
        return toResponse(actor.tenantId(), submitted);
    }

    @Transactional
    public ReportResponse review(TeamPrincipal actor, long reportId, ReportReviewRequest request) {
        requirePermission(actor, Permissions.REPORT_REVIEW, "REPORT_REVIEW", Long.toString(reportId));
        ReportRepository.ReportRow row = requireVisible(actor, reportId, "REPORT_REVIEW");
        if (!"SUBMITTED".equals(row.status())) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "只能点评已提交的日报");
        }
        Instant now = Instant.now();
        String comment = request == null ? null : request.comment();
        int updated = reports.review(actor.tenantId(), reportId, actor.userId(), comment, now);
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "只能点评已提交的日报");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reviewed_at", now.toString());
        payload.put("reviewer_id", actor.userId());
        outbox.append(new OutboxRecord(
                actor.tenantId(), "daily_report", reportId, "report.reviewed", payload, traceparent()));
        audit.record(success(actor, "REPORT_REVIEW", reportId, Map.of()));
        return toResponse(actor.tenantId(), reports.find(actor.tenantId(), reportId).orElseThrow());
    }

    @Transactional
    public ReportResponse sendBack(TeamPrincipal actor, long reportId, ReportReturnRequest request) {
        requirePermission(actor, Permissions.REPORT_REVIEW, "REPORT_RETURN", Long.toString(reportId));
        ReportRepository.ReportRow row = requireVisible(actor, reportId, "REPORT_RETURN");
        if (!"SUBMITTED".equals(row.status())) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "只能退回已提交的日报");
        }
        int updated = reports.sendBack(actor.tenantId(), reportId, request.reason().trim());
        if (updated != 1) {
            throw ApiException.conflict(ErrorCode.CONFLICT, "只能退回已提交的日报");
        }
        audit.record(success(actor, "REPORT_RETURN", reportId, Map.of()));
        return toResponse(actor.tenantId(), reports.find(actor.tenantId(), reportId).orElseThrow());
    }

    private ReportRepository.ReportRow requireVisible(TeamPrincipal actor, long reportId, String action) {
        ReportRepository.ReportRow row = reports.find(actor.tenantId(), reportId).orElse(null);
        List<Long> deptIds = visibleDeptIds(actor);
        if (row == null || !reports.visible(actor.dataScope(), actor.userId(), deptIds, row)) {
            audit.recordInNewTransaction(denied(actor, action, Long.toString(reportId), row == null ? "not_found" : "out_of_scope"));
            throw ApiException.notFound("日报不存在");
        }
        return row;
    }

    private void requirePermission(TeamPrincipal actor, String permission, String action, String resourceId) {
        if (!actor.hasPermission(permission)) {
            audit.recordInNewTransaction(denied(actor, action, resourceId, "missing_permission"));
            throw ApiException.forbidden("没有权限");
        }
    }

    private void denyVisible(TeamPrincipal actor, String action, long reportId, String reason) {
        audit.recordInNewTransaction(denied(actor, action, Long.toString(reportId), reason));
    }

    private List<Long> visibleDeptIds(TeamPrincipal actor) {
        if (actor.dataScope() != DataScope.DEPT_AND_SUB) {
            return List.of();
        }
        return depts.descendantIds(actor.tenantId(), actor.deptId());
    }

    private MappedDraft mapDraft(ReportDraftWriteRequest request) {
        JsonNode content = request.content();
        if (content != null && !content.isNull() && content.isObject()
                && (content.has("done") || content.has("hours") || content.has("planTomorrow") || content.has("summary"))) {
            String problems = joinTexts(content.path("blockers"));
            if (problems.isBlank()) {
                problems = content.path("summary").asText("");
            }
            String tomorrow = joinTexts(content.path("planTomorrow"));
            List<String> workTexts = new ArrayList<>();
            collectTexts(content.path("done"), workTexts);
            collectTexts(content.path("inProgress"), workTexts);
            List<ReportRepository.ItemRow> items = new ArrayList<>();
            JsonNode hours = content.path("hours");
            if (hours.isArray() && !hours.isEmpty()) {
                int workIndex = 0;
                for (JsonNode hour : hours) {
                    BigDecimal value = parseHours(hour);
                    String taskRef = hour.path("taskRef").asText("");
                    Long taskId = parseTaskRef(taskRef);
                    String text = workIndex < workTexts.size()
                            ? workTexts.get(workIndex++)
                            : fallbackItemText(content);
                    items.add(new ReportRepository.ItemRow(ids.next(), taskId, text, value));
                }
                if (workIndex < workTexts.size()) {
                    ReportRepository.ItemRow last = items.remove(items.size() - 1);
                    StringBuilder merged = new StringBuilder(last.content());
                    while (workIndex < workTexts.size()) {
                        merged.append("；").append(workTexts.get(workIndex++));
                    }
                    items.add(new ReportRepository.ItemRow(last.id(), last.taskId(), merged.toString(), last.hours()));
                }
            } else if (!workTexts.isEmpty()) {
                for (String text : workTexts) {
                    items.add(new ReportRepository.ItemRow(ids.next(), null, text, new BigDecimal("0.5")));
                }
            } else {
                items.add(new ReportRepository.ItemRow(
                        ids.next(), null, fallbackItemText(content), new BigDecimal("0.5")));
            }
            return new MappedDraft(problems, tomorrow, items);
        }
        return new MappedDraft(
                request.problems(),
                request.tomorrowPlan(),
                toItems(request.items()));
    }

    private static String joinTexts(JsonNode array) {
        if (array == null || !array.isArray() || array.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        array.forEach(item -> {
            String text = item.path("text").asText("");
            if (!text.isBlank()) {
                parts.add(text);
            }
        });
        return String.join("；", parts);
    }

    private static void collectTexts(JsonNode array, List<String> target) {
        if (array == null || !array.isArray()) {
            return;
        }
        array.forEach(item -> {
            String text = item.path("text").asText("");
            if (!text.isBlank()) {
                target.add(text);
            }
        });
    }

    private static BigDecimal parseHours(JsonNode hour) {
        BigDecimal value = hour.path("value").isNumber()
                ? hour.get("value").decimalValue()
                : new BigDecimal(hour.path("value").asText("0"));
        if (value.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0
                || value.compareTo(new BigDecimal("0.5")) < 0) {
            throw ApiException.unprocessable("耗时必须是 0.5 小时的倍数");
        }
        return value;
    }

    private static String fallbackItemText(JsonNode content) {
        String summary = content.path("summary").asText("");
        return summary.isBlank() ? "AI 日报草稿" : summary;
    }

    private static Long parseTaskRef(String taskRef) {
        if (taskRef == null || taskRef.isBlank()) {
            return null;
        }
        String raw = taskRef.startsWith("T-") ? taskRef.substring(2) : taskRef;
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private record MappedDraft(String problems, String tomorrowPlan, List<ReportRepository.ItemRow> items) {
    }

    private List<ReportRepository.ItemRow> toItems(List<ReportItemRequest> items) {
        if (items == null) {
            return List.of();
        }
        List<ReportRepository.ItemRow> rows = new ArrayList<>();
        for (ReportItemRequest item : items) {
            BigDecimal hours = item.hours();
            if (hours.multiply(BigDecimal.valueOf(2)).stripTrailingZeros().scale() > 0) {
                throw ApiException.unprocessable("耗时必须是 0.5 小时的倍数");
            }
            Long taskId = parseOptionalId(item.taskId());
            rows.add(new ReportRepository.ItemRow(ids.next(), taskId, item.content(), hours));
        }
        return rows;
    }

    private ReportResponse toResponse(long tenantId, ReportRepository.ReportRow row) {
        List<ReportItemResponse> items = reports.items(tenantId, row.id()).stream()
                .map(item -> new ReportItemResponse(
                        Long.toString(item.id()),
                        item.taskId() == null ? null : Long.toString(item.taskId()),
                        item.content(),
                        item.hours()))
                .toList();
        return new ReportResponse(
                Long.toString(row.id()),
                Long.toString(row.userId()),
                Long.toString(row.deptId()),
                row.reportDate().toString(),
                row.status(),
                row.problems(),
                row.tomorrowPlan(),
                row.late(),
                row.submittedAt() == null ? null : row.submittedAt().toString(),
                row.reviewedAt() == null ? null : row.reviewedAt().toString(),
                row.reviewerId() == null ? null : Long.toString(row.reviewerId()),
                row.reviewComment(),
                row.returnReason(),
                row.source(),
                row.aiDraftId() == null ? null : Long.toString(row.aiDraftId()),
                row.version(),
                hoursTotal(tenantId, row.id()),
                items);
    }

    private BigDecimal hoursTotal(long tenantId, long reportId) {
        return reports.items(tenantId, reportId).stream()
                .map(ReportRepository.ItemRow::hours)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static boolean isLate(LocalDate reportDate, Instant submittedAt) {
        ZonedDateTime deadline = reportDate.atTime(LocalTime.of(23, 59, 59)).atZone(BUSINESS_ZONE);
        return submittedAt.isAfter(deadline.toInstant());
    }

    private static AuditRecord success(TeamPrincipal actor, String action, long reportId, Map<String, Object> detail) {
        return new AuditRecord(
                actor.tenantId(), actor.userId(), action, "daily_report", Long.toString(reportId),
                "SUCCESS", actor.dataScope().name(), detail, null);
    }

    private static AuditRecord denied(TeamPrincipal actor, String action, String resourceId, String reason) {
        return new AuditRecord(
                actor.tenantId(), actor.userId(), action, "daily_report", resourceId,
                "DENIED", actor.dataScope().name(), Map.of("reason", reason), null);
    }

    private static Long parseOptionalId(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException ex) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "id 不合法");
        }
    }

    private static String traceparent() {
        String traceId = TraceIds.current();
        if (traceId == null || !traceId.matches("[0-9a-f]{32}")) {
            return null;
        }
        return "00-" + traceId + "-0000000000000000-01";
    }
}
