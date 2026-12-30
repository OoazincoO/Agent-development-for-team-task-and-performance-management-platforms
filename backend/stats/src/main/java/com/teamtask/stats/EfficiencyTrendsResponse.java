package com.teamtask.stats;

import java.util.List;

public record EfficiencyTrendsResponse(
        String from,
        String to,
        String grain,
        String dueBasis,
        List<EfficiencyTrendPoint> points
) {
}
