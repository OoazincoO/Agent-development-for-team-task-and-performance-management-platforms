package com.teamtask.common.web;

public final class ClientRequest {

    public record Info(String ip, String userAgent, String requestId) {
    }

    private static final ThreadLocal<Info> CURRENT = new ThreadLocal<>();

    private ClientRequest() {
    }

    public static void set(Info info) {
        CURRENT.set(info);
    }

    public static Info get() {
        return CURRENT.get();
    }

    public static void clear() {
        CURRENT.remove();
    }
}
