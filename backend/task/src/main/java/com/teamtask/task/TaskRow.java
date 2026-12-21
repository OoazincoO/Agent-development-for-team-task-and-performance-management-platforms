package com.teamtask.task;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record TaskRow(
        long id,
        long tenantId,
        Long parentId,
        String title,
        String description,
        String status,
        String priority,
        long assigneeId,
        long deptId,
        long creatorId,
        LocalDate dueDate,
        LocalDate baselineDueDate,
        BigDecimal estimateHours,
        boolean blocked,
        String blockedReason,
        String closeReason,
        int reworkCount,
        boolean leaf,
        boolean backfill,
        String source,
        Long aiDraftId,
        Instant createdAt,
        Instant firstInProgressAt,
        Instant lastSubmittedAt,
        Instant acceptedSubmittedAt,
        Instant completedAt,
        Instant closedAt,
        int version,
        boolean deleted
) {
}
