package com.teamtask.report;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;

public record ReportItemRequest(
        String taskId,
        @NotBlank String content,
        @NotNull @DecimalMin("0.5") BigDecimal hours
) {
}
