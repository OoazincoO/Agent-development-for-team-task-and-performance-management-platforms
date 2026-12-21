package com.teamtask.common.security;

import java.util.List;
import java.util.Map;

public final class BuiltinRoles {

    public record Grant(String roleCode, DataScope dataScope, List<String> permissions) {
    }

    public static final List<Grant> GRANTS = List.of(
            new Grant(Roles.EMPLOYEE, DataScope.SELF, List.of(
                    Permissions.USER_READ, Permissions.DEPT_READ,
                    Permissions.TASK_READ, Permissions.TASK_WRITE,
                    Permissions.REPORT_READ, Permissions.REPORT_WRITE)),
            new Grant(Roles.DEPT_LEADER, DataScope.DEPT_AND_SUB, List.of(
                    Permissions.USER_READ, Permissions.DEPT_READ,
                    Permissions.TASK_READ, Permissions.TASK_WRITE, Permissions.TASK_ACCEPT,
                    Permissions.TASK_CLOSE, Permissions.TASK_DUE_APPROVE,
                    Permissions.REPORT_READ, Permissions.REPORT_WRITE, Permissions.REPORT_REVIEW)),
            new Grant(Roles.SUPER_ADMIN, DataScope.ALL, List.of(
                    Permissions.USER_READ, Permissions.DEPT_READ, Permissions.USER_DISABLE, Permissions.DEPT_WRITE,
                    Permissions.TASK_READ, Permissions.TASK_WRITE, Permissions.TASK_ACCEPT,
                    Permissions.TASK_CLOSE, Permissions.TASK_DUE_APPROVE,
                    Permissions.REPORT_READ, Permissions.REPORT_WRITE, Permissions.REPORT_REVIEW))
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
