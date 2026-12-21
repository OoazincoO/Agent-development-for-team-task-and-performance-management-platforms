package com.teamtask.report;

import jakarta.validation.constraints.NotBlank;

public record ReportReturnRequest(@NotBlank String reason) {
}
