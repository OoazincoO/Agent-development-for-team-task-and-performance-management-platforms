package com.teamtask.task;

import java.util.Set;

public final class CloseReason {

    public static final Set<String> CODES = Set.of(
            "CANCELLED", "DUPLICATE", "INVALID", "MERGED", "ABANDONED");

    private CloseReason() {
    }

    public static boolean valid(String value) {
        return value != null && CODES.contains(value);
    }
}
