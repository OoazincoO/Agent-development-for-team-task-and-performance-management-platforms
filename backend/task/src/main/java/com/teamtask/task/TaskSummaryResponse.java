package com.teamtask.task;

public record TaskSummaryResponse(
        String id,
        String title,
        String status,
        String priority,
        PersonView assignee,
        String dueDate,
        boolean blocked,
        int version,
        String parentId,
        ChildProgressView childProgress
) {
}
