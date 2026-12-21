package com.teamtask.report;

import java.math.BigDecimal;
import java.util.List;

public record ReportResponse(
        String id,
        String userId,
        String deptId,
        String reportDate,
        String status,
        String problems,
        String tomorrowPlan,
        boolean late,
        String submittedAt,
        String reviewedAt,
        String reviewerId,
        String reviewComment,
        String returnReason,
        String source,
        String aiDraftId,
        int version,
        BigDecimal hoursTotal,
        List<ReportItemResponse> items
) {
}
