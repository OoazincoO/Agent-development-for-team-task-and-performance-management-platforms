package com.teamtask.stats;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.security.TeamPrincipal;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/stats")
@Tag(name = "统计")
@SecurityRequirement(name = "bearerAuth")
public class StatsController {

    private final StatsService stats;

    public StatsController(StatsService stats) {
        this.stats = stats;
    }

    @GetMapping("/efficiency")
    @Operation(summary = "团队任务效能总览。按调用者数据范围聚合")
    public EfficiencyOverviewResponse efficiency(
            Authentication authentication,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String dueBasis) {
        return stats.efficiencyOverview(principal(authentication), from, to, dueBasis);
    }

    @GetMapping("/efficiency/trends")
    @Operation(summary = "团队任务效能趋势。grain=WEEK 或 MONTH")
    public EfficiencyTrendsResponse efficiencyTrends(
            Authentication authentication,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String grain,
            @RequestParam(required = false) String dueBasis) {
        return stats.efficiencyTrends(principal(authentication), from, to, grain, dueBasis);
    }

    @GetMapping("/ai")
    @Operation(summary = "AI 运行与成本观测。员工不可查看")
    public AiOverviewResponse ai(
            Authentication authentication,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return stats.aiOverview(principal(authentication), from, to);
    }

    @GetMapping("/ai/trends")
    @Operation(summary = "AI 运行与成本趋势。grain=DAY 或 WEEK")
    public AiTrendsResponse aiTrends(
            Authentication authentication,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String grain) {
        return stats.aiTrends(principal(authentication), from, to, grain);
    }

    private static TeamPrincipal principal(Authentication authentication) {
        if (authentication == null || !(authentication.getPrincipal() instanceof TeamPrincipal principal)) {
            throw ApiException.unauthorized(ErrorCode.UNAUTHORIZED, "未登录");
        }
        return principal;
    }
}
