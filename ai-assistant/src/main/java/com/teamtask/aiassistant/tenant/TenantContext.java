package com.teamtask.aiassistant.tenant;

public final class TenantContext {

    private static final ThreadLocal<Long> CURRENT = new ThreadLocal<>();

    private TenantContext() {
    }

    public static void set(long tenantId) {
        CURRENT.set(tenantId);
    }

    public static long require() {
        Long value = CURRENT.get();
        if (value == null) {
            throw new IllegalStateException("缺少租户上下文");
        }
        return value;
    }

    public static void clear() {
        CURRENT.remove();
    }
}
