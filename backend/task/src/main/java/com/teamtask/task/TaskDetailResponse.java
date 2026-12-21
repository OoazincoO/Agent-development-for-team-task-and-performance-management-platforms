package com.teamtask.task;

public record TaskDetailResponse(
        String id,
        String title,
        String status,
        String priority,
        PersonView assignee,
        String dueDate,
        boolean blocked,
        int version,
        String parentId,
        ChildProgressView childProgress,
        String description,
        PersonView creator,
        String deptName,
        String blockedReason,
        String closeReason,
        String lastReason,
        String parentTitle
) {
}
