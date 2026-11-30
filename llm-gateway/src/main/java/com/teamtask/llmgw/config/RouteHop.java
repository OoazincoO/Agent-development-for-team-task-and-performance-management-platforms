package com.teamtask.llmgw.config;

public record RouteHop(String logicalModel, String actualModel, boolean thinkingEnabled, String reasoningEffort) {

    public String thinkingMode() {
        return thinkingEnabled ? Models.THINKING_ENABLED : Models.THINKING_DISABLED;
    }

    public String headerValue() {
        String value = logicalModel + ":" + actualModel;
        return thinkingEnabled ? value + "+thinking" : value;
    }
}