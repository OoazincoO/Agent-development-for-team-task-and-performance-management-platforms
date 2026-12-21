package com.teamtask.task;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record BlockedRequest(
        @NotNull Integer version,
        @NotNull Boolean blocked,
        @NotBlank String reason,
        @NotEmpty List<String> dependencyTaskIds
) {
}
