package com.teamtask.task;

import jakarta.validation.constraints.NotNull;

public record TransitRequest(
        @NotNull Integer version,
        String reason,
        String closeReason
) {
}
