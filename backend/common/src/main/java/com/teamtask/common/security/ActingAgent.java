package com.teamtask.common.security;

public final class ActingAgent {

    private static final ThreadLocal<String> CURRENT = new ThreadLocal<>();

    private ActingAgent() {
    }

    public static void set(String actor) {
        if (actor == null || actor.isBlank()) {
            CURRENT.remove();
            return;
        }
        CURRENT.set(actor);
    }

    public static String current() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
