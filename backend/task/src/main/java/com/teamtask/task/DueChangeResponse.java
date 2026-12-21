package com.teamtask.task;

public record DueChangeResponse(
        String id,
        String taskId,
        String oldDueDate,
        String newDueDate,
        String reasonType,
        String reason,
        String applicantId,
        String approverId,
        String status,
        boolean resetsBaseline
) {
}
