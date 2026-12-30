package com.teamtask.stats;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

final class StatsRows {

    private StatsRows() {
    }

    record TaskStatRow(
            long id,
            String status,
            String closeReason,
            long assigneeId,
            long deptId,
            long creatorId,
            LocalDate dueDate,
            LocalDate baselineDueDate,
            boolean leaf,
            boolean backfill,
            Instant createdAt,
            Instant firstInProgressAt,
            Instant lastSubmittedAt,
            Instant acceptedSubmittedAt,
            Instant completedAt
    ) {
        LocalDate dueOn(boolean baseline) {
            if (baseline && baselineDueDate != null) {
                return baselineDueDate;
            }
            return dueDate;
        }
    }

    record DueChangeStatRow(
            long taskId,
            LocalDate oldDueDate,
            LocalDate newDueDate,
            String reasonType,
            boolean resetsBaseline,
            Instant occurredAt
    ) {
        boolean postponed() {
            return newDueDate.isAfter(oldDueDate);
        }

        boolean baselineReset() {
            return "REQUIREMENT_CHANGE".equals(reasonType) && resetsBaseline;
        }
    }

    record LlmUsageStatRow(
            String callMode,
            String logicalModel,
            String status,
            String degradeReason,
            boolean realModelOk,
            int inputTokens,
            int outputTokens,
            BigDecimal cost,
            Instant startedAt,
            Long deptId
    ) {
        boolean realModelCall() {
            return "LIVE".equals(callMode) || "RECORD".equals(callMode);
        }
    }

    record AiTraceStatRow(
            Integer durationMs,
            boolean replay,
            Instant startedAt,
            Long deptId
    ) {
    }
}
