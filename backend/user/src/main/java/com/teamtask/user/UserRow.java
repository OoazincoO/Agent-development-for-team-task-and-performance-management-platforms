package com.teamtask.user;

public record UserRow(
        long id,
        long tenantId,
        long deptId,
        String name,
        int status,
        int scopeVer,
        boolean platformAdmin
) {
}
