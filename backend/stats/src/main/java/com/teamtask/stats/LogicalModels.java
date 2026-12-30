package com.teamtask.stats;

public final class LogicalModels {

    private LogicalModels() {
    }

    public static String displayName(String logicalModel) {
        if (logicalModel == null) {
            return null;
        }
        return switch (logicalModel) {
            case "CHAT" -> "对话模型";
            case "REASONER" -> "推理模型";
            default -> logicalModel;
        };
    }
}
