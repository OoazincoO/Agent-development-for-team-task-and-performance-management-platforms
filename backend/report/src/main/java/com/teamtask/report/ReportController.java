package com.teamtask.report;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/reports")
@Tag(name = "日报")
@SecurityRequirement(name = "bearerAuth")
public class ReportController {

    private final ReportService reports;

    public ReportController(ReportService reports) {
        this.reports = reports;
    }

    @GetMapping
    @Operation(summary = "按数据范围列出日报")
    public PageResponse<ReportResponse> list(
            Authentication authentication,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return reports.list(principal(authentication), page, size);
    }

    @PostMapping
    @Operation(summary = "创建或更新本人草稿。必须带 Idempotency-Key")
    public ReportResponse create(Authentication authentication, @Valid @RequestBody ReportWriteRequest request) {
        return reports.create(principal(authentication), request);
    }

    @PutMapping("/{date}/draft")
    @Operation(summary = "写入本人指定日期的日报草稿，不代提交。必须带 Idempotency-Key")
    public ReportResponse saveDraft(
            Authentication authentication,
            @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestBody ReportDraftWriteRequest request) {
        return reports.saveAiDraft(principal(authentication), date, request);
    }

    @PostMapping("/{id}/submit")
    @Operation(summary = "本人提交日报")
    public ReportResponse submit(Authentication authentication, @PathVariable long id) {
        return reports.submit(principal(authentication), id);
    }

    @PostMapping("/{id}/review")
    @Operation(summary = "主管点评日报")
    public ReportResponse review(
            Authentication authentication,
            @PathVariable long id,
            @RequestBody(required = false) ReportReviewRequest request) {
        return reports.review(principal(authentication), id, request);
    }

    @PostMapping("/{id}/return")
    @Operation(summary = "主管退回日报")
    public ReportResponse sendBack(
            Authentication authentication,
            @PathVariable long id,
            @Valid @RequestBody ReportReturnRequest request) {
        return reports.sendBack(principal(authentication), id, request);
    }

    private static TeamPrincipal principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof TeamPrincipal principal)) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "未登录");
        }
        return principal;
    }
}
