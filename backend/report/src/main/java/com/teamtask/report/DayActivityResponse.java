package com.teamtask.report;

import java.math.BigDecimal;
import java.util.List;

public record DayActivityResponse(
        String date,
        List<ActivityItem> activities,
        String yesterdayPlan,
        List<OpenTaskItem> openTasks
) {

    public record ActivityItem(
            String ref,
            String kind,
            String taskRef,
            String text,
            BigDecimal hours
    ) {
    }

    public record OpenTaskItem(
            String taskRef,
            String title,
            String due
    ) {
    }
}
