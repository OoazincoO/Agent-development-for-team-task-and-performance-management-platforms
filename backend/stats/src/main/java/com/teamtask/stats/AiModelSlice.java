package com.teamtask.stats;

public record AiModelSlice(
        String logicalModel,
        String displayName,
        int realModelCalls,
        int realModelOk,
        Double realModelSuccessRate,
        long inputTokens,
        long outputTokens,
        String costCny
) {
}
