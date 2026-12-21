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
        Set<Long> visibleDeptIds,
        Set<String> roles,
        String jti
) {
    public UserPrincipal(
            long userId,
            long tenantId,
            long deptId,
            String role,
            int scopeVer,
            String name,
            String dataScope,
            Set<Long> visibleDeptIds,
            Set<String> roles) {
        this(userId, tenantId, deptId, role, scopeVer, name, dataScope, visibleDeptIds, roles, null);
    }

    public UserPrincipal(
            long userId,
            long tenantId,
            long deptId,
            String role,
            int scopeVer,
            String name,
            String dataScope,
            Set<Long> visibleDeptIds) {
        this(userId, tenantId, deptId, role, scopeVer, name, dataScope, visibleDeptIds,
                role == null || role.isBlank() ? Set.of() : Set.of(role), null);
    }

    public boolean hasRole(String candidate) {
        return role != null && role.equals(candidate) || roles != null && roles.contains(candidate);
    }

    public UserPrincipal withJti(String jti) {
        String value = jti == null || jti.isBlank() ? null : jti;
        return new UserPrincipal(userId, tenantId, deptId, role, scopeVer, name, dataScope, visibleDeptIds, roles, value);
    }

    public UserPrincipal withVisibleDepts(Set<Long> visibleDeptIds) {
        return new UserPrincipal(userId, tenantId, deptId, role, scopeVer, name, dataScope,
                Set.copyOf(visibleDeptIds), roles, jti);
    }

    public boolean deptVisible(Long deptId) {
        if ("ALL".equals(dataScope)) {
            return true;
        }
        return deptId != null && visibleDeptIds.contains(deptId);
    }
}
