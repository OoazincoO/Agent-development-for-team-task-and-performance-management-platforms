package com.teamtask.stats;

import java.util.Map;

public record EfficiencyOverviewResponse(
        String from,
        String to,
        String dueBasis,
        Map<String, Integer> statusBreakdown,
        RateView completion,
        RateView delay,
        int overdueOpen,
        DeadlineChangeView deadlineChanges,
        DurationView leadTime,
        DurationView cycleTime
) {
}
