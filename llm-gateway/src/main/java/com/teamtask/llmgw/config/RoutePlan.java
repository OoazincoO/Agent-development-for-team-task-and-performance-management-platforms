package com.teamtask.llmgw.config;

public record RoutePlan(
        RouteHop primary,
        RouteHop fallback,
        int repairLimit,
        double temperature,
        int maxTokens,
        int maxRetries,
        int modelConfigVersion
) {
    public String fallbackDegradeReason() {
        return Models.CHAT.equals(fallback.logicalModel()) ? "FAST_MODEL" : "BACKUP_MODEL";
    }
}