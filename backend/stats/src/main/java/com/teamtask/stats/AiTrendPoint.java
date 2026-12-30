package com.teamtask.stats;

public record AiTrendPoint(
        String periodStart,
        String periodEnd,
        int callVolume,
        int realModelCalls,
        int realModelOk,
        Double realModelSuccessRate,
        long inputTokens,
        long outputTokens,
        String costCny,
        Integer latencyP50Ms,
        Integer latencyP95Ms
) {
}
