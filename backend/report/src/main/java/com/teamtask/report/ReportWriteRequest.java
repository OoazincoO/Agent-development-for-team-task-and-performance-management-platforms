package com.teamtask.report;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;
import java.util.List;

public record ReportWriteRequest(
        @NotNull LocalDate reportDate,
        String problems,
        String tomorrowPlan,
        String source,
        String aiDraftId,
        @Valid List<ReportItemRequest> items
) {
}
