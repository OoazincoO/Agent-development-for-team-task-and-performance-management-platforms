package com.teamtask.stats;

public record DeadlineChangeView(
        int dueValidDenominator,
        int postponedTasks,
        int requirementChangeBaselineResets,
        int otherPostponements,
        RateView changeRate
) {
}
