package com.teamtask.task;

import java.math.BigDecimal;
import java.util.List;

public record SubtaskBatchRequest(
        String source,
        String aiTraceId,
        Long draftId,
        List<SubtaskItemRequest> subtasks
) {

    public record SubtaskItemRequest(
            Integer index,
            String title,
            String description,
            BigDecimal estimateHours,
            String priority,
            List<Integer> dependsOn,
            String acceptance,
            String assigneeId,
            String dueDate
    ) {
    }
}
