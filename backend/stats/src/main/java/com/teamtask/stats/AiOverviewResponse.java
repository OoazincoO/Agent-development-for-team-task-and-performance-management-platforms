package com.teamtask.stats;

import java.util.List;
import java.util.Map;

public record AiOverviewResponse(
        String from,
        String to,
        int callVolume,
        Map<String, Integer> callVolumeByCallMode,
        int realModelCalls,
        int realModelOk,
        Double realModelSuccessRate,
        long inputTokens,
        long outputTokens,
        String costCny,
        Integer latencyP50Ms,
        Integer latencyP95Ms,
        Map<String, Integer> degradation,
        List<AiModelSlice> byLogicalModel
) {
}
