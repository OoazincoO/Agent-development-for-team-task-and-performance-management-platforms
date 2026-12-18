package com.teamtask.common.security;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

public record TeamPrincipal(
        long userId,
        long tenantId,
        long deptId,
        String name,
        int scopeVer,
        Set<String> roles,
        Set<String> permissions,
        DataScope dataScope,
        boolean platformAdmin
) {

    public TeamPrincipal {
        roles = roles == null ? Set.of() : Set.copyOf(roles);
        permissions = permissions == null ? Set.of() : Set.copyOf(permissions);
    }

    public static TeamPrincipal from(ActiveAccount account) {
        return new TeamPrincipal(
                account.userId(),
                account.tenantId(),
                account.deptId(),
                account.name(),
                account.scopeVer(),
                account.roles(),
                account.permissions(),
                account.dataScope(),
                account.platformAdmin());
    }

    public boolean hasPermission(String permission) {
        return permissions.contains(permission);
    }

    public boolean superAdmin() {
        return roles.contains(Roles.SUPER_ADMIN);
    }

    public List<String> displayedRoles() {
        List<String> values = new ArrayList<>(roles);
        values.sort(String::compareTo);
        if (platformAdmin) {
            values.add(Roles.PLATFORM_ADMIN);
        }
        return List.copyOf(values);
    }
}
