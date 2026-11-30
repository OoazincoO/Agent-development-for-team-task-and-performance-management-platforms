package com.teamtask.aiassistant.gateway;

public final class LogicalModels {

    public static final String CHAT = "对话模型";
    public static final String REASONER = "推理模型";
    public static final String RULE = "RULE_TEMPLATE";
    public static final String FEATURE_DEFAULT = "feature-default";

    private LogicalModels() {
    }

    public static String fromGatewayHeader(String raw) {
        if (raw == null || raw.isBlank()) {
            return CHAT;
        }
        String value = raw.trim();
        if (value.startsWith(RULE)) {
            return RULE;
        }
        if (value.startsWith("reasoner")) {
            return REASONER;
        }
        if (value.startsWith("chat")) {
            return CHAT;
        }
        if (CHAT.equals(value) || REASONER.equals(value)) {
            return value;
        }
        return CHAT;
    }
}
