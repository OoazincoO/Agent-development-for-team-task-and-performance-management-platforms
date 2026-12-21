package com.teamtask.task;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

public record TaskWriteRequest(
        @NotBlank @Size(max = 200) String title,
        String description,
        String priority,
        @NotBlank String assigneeId,
        @NotNull LocalDate dueDate,
        String parentId,
        BigDecimal estimateHours,
        List<String> participantIds,
        Integer version
) {
}
