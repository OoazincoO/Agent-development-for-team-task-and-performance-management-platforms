package com.teamtask.stats;

import java.util.List;

public record AiTrendsResponse(
        String from,
        String to,
        String grain,
        List<AiTrendPoint> points
) {
}
