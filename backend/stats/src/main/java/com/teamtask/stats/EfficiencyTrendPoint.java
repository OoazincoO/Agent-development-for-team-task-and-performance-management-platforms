package com.teamtask.stats;

public record EfficiencyTrendPoint(
        String periodStart,
        String periodEnd,
        RateView completion,
        RateView delay,
        DeadlineChangeView deadlineChanges,
        DurationView leadTime,
        DurationView cycleTime
) {
}
