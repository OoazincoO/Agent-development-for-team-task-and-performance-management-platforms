package com.teamtask.report;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.List;

public record ReportDraftWriteRequest(
        String source,
        Long aiDraftId,
        String aiTraceId,
        JsonNode content,
        String problems,
        String tomorrowPlan,
        List<ReportItemRequest> items
) {
}
