package com.teamtask.task;

import java.util.Set;

public final class DueReasonType {

    public static final Set<String> CODES = Set.of(
            "REQUIREMENT_CHANGE", "DELAY", "DEPENDENCY_BLOCKED", "UNDERESTIMATED", "OTHER");

    private DueReasonType() {
    }

    public static boolean valid(String value) {
        return value != null && CODES.contains(value);
    }
}
