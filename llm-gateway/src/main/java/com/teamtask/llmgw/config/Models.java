package com.teamtask.llmgw.config;

public final class Models {

    public static final String CHAT = "chat";
    public static final String REASONER = "reasoner";
    public static final String RULE_TEMPLATE = "rule_template";
    public static final String FEATURE_DEFAULT = "feature-default";

    public static final String THINKING_ENABLED = "ENABLED";
    public static final String THINKING_DISABLED = "DISABLED";

    private Models() {
    }

    public static boolean isLogical(String model) {
        return CHAT.equals(model) || REASONER.equals(model) || FEATURE_DEFAULT.equals(model);
    }
}
