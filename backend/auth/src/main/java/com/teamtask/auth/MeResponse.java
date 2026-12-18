package com.teamtask.auth;

import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.TeamPrincipal;

import java.util.List;

public record MeResponse(
        String id,
        String name,
        String tenantId,
        String deptId,
        String status,
        List<String> roles,
        List<String> permissions,
        String dataScope,
        boolean platformAdmin
) {

    public static MeResponse from(ActiveAccount account) {
        TeamPrincipal principal = TeamPrincipal.from(account);
        return new MeResponse(
                Long.toString(account.userId()),
                account.name(),
                Long.toString(account.tenantId()),
                Long.toString(account.deptId()),
                account.status() == 1 ? "ACTIVE" : "DISABLED",
                principal.displayedRoles(),
                account.permissions().stream().sorted().toList(),
                account.dataScope().name(),
                account.platformAdmin());
    }
}
