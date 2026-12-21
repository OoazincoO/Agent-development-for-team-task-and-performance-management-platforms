package com.teamtask.task;

import java.util.List;

public record BoardColumnResponse(String status, List<TaskSummaryResponse> tasks) {
}
