package com.teamtask.report;

import java.math.BigDecimal;

public record ReportItemResponse(String id, String taskId, String content, BigDecimal hours) {
}
