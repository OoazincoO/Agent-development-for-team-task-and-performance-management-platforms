package com.teamtask.common.security;

import java.util.Set;

public record ActiveAccount(
        long userId,
        long tenantId,
        long deptId,
        String name,
        int status,
        int scopeVer,
        boolean platformAdmin,
        Set<String> roles,
        Set<String> permissions
) {

    public ActiveAccount {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
    }

    public DataScope dataScope() {
        return DataScope.widest(roles);
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }

    public boolean superAdmin() {
        return roles.contains(Roles.SUPER_ADMIN);
    }
}
