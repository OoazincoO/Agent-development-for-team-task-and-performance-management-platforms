package com.teamtask.common.security;

import java.util.List;
import java.util.Map;

public final class BuiltinRoles {

    public record Grant(String roleCode, DataScope dataScope, List<String> permissions) {
    }

    public static final List<Grant> GRANTS = List.of(
            new Grant(Roles.EMPLOYEE, DataScope.SELF, List.of(Permissions.USER_READ, Permissions.DEPT_READ)),
            new Grant(Roles.DEPT_LEADER, DataScope.DEPT_AND_SUB,
                    List.of(Permissions.USER_READ, Permissions.DEPT_READ, Permissions.USER_DISABLE)),
            new Grant(Roles.SUPER_ADMIN, DataScope.ALL, List.of(
                    Permissions.USER_READ, Permissions.DEPT_READ, Permissions.USER_DISABLE, Permissions.DEPT_WRITE))
    );

    private static final Map<String, DataScope> SCOPES = Map.of(
            Roles.EMPLOYEE, DataScope.SELF,
            Roles.DEPT_LEADER, DataScope.DEPT_AND_SUB,
            Roles.SUPER_ADMIN, DataScope.ALL
    );

    private BuiltinRoles() {
    }

    public static DataScope scopeOf(String roleCode) {
        return SCOPES.getOrDefault(roleCode, DataScope.SELF);
    }
}
