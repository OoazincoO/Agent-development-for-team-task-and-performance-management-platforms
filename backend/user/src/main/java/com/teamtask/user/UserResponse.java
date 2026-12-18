package com.teamtask.user;

import com.teamtask.common.security.Roles;

import java.util.ArrayList;
import java.util.List;

public record UserResponse(
        String id,
        String name,
        String deptId,
        String status,
        List<String> roles,
        boolean platformAdmin
) {

    public static UserResponse from(UserRow row, List<String> roles) {
        List<String> displayed = new ArrayList<>(roles);
        displayed.sort(String::compareTo);
        if (row.platformAdmin() && !displayed.contains(Roles.PLATFORM_ADMIN)) {
            displayed.add(Roles.PLATFORM_ADMIN);
        }
        String status = row.status() == 1 ? "ACTIVE" : "DISABLED";
        return new UserResponse(
                Long.toString(row.id()),
                row.name(),
                Long.toString(row.deptId()),
                status,
                List.copyOf(displayed),
                row.platformAdmin());
    }
}
