package com.teamtask.aiassistant.security;

import java.util.Set;

public record UserPrincipal(
        long userId,
        long tenantId,
        long deptId,
        String role,
        int scopeVer,
        String name,
        String dataScope,
        Set<Long> visibleDeptIds
) {
    public boolean deptVisible(Long deptId) {
        if ("ALL".equals(dataScope)) {
            return true;
        }
        return deptId != null && visibleDeptIds.contains(deptId);
    }
}
