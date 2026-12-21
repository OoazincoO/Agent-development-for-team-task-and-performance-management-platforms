package com.teamtask.task;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;

import java.time.LocalDate;

public record DueChangeRequest(
        @NotNull LocalDate newDueDate,
        @NotBlank String reasonType,
        String reason,
        Integer version
) {
}
