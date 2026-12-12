package com.teamtask.user;

import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.security.DataScope;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.Roles;
import com.teamtask.common.security.SessionRevoker;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import com.teamtask.common.web.Pages;
import com.teamtask.org.DeptRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;

@Service
public class UserDirectoryService {

    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");

    private final UserRepository users;
    private final DeptRepository depts;
    private final AuditSink audit;
    private final SessionRevoker sessions;

    public UserDirectoryService(
            UserRepository users,
            DeptRepository depts,
            AuditSink audit,
            SessionRevoker sessions) {
        this.users = users;
        this.depts = depts;
        this.audit = audit;
        this.sessions = sessions;
    }

    @Transactional
    public PageResponse<UserResponse> list(TeamPrincipal actor, int page, int size) {
        Pages.Window window = Pages.of(page, size);
        if (!actor.hasPermission(Permissions.USER_READ)) {
            audit.recordInNewTransaction(denied(actor, "USER_READ", null, "missing_permission"));
            throw ApiException.forbidden("没有查看用户的权限");
        }
        List<Long> deptIds = visibleDeptIds(actor);
        List<UserResponse> items = users.list(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds,
                        window.offset(), window.size())
                .stream()
                .map(row -> UserResponse.from(row, users.rolesOf(actor.tenantId(), row.id())))
                .toList();
        long total = users.count(actor.tenantId(), actor.dataScope(), actor.userId(), deptIds);
        return new PageResponse<>(items, total);
    }

    @Transactional
    public UserResponse get(TeamPrincipal actor, long userId) {
        UserRow row = users.find(actor.tenantId(), userId).orElse(null);
        if (row == null || !canSee(actor, row)) {
            hide(actor, userId, row == null ? "not_found" : "out_of_scope");
        }
        if (!actor.hasPermission(Permissions.USER_READ)) {
            audit.recordInNewTransaction(denied(actor, "USER_READ", Long.toString(userId), "missing_permission"));
            throw ApiException.forbidden("没有查看用户的权限");
        }
        return UserResponse.from(row, users.rolesOf(actor.tenantId(), userId));
    }

    @Transactional
    public UserResponse disable(TeamPrincipal actor, long userId) {
        UserRow row = users.find(actor.tenantId(), userId).orElse(null);
        if (row == null || !canSee(actor, row)) {
            hide(actor, userId, row == null ? "not_found" : "out_of_scope");
        }
        if (!actor.hasPermission(Permissions.USER_DISABLE)) {
            audit.recordInNewTransaction(denied(actor, "USER_DISABLE", Long.toString(userId), "missing_permission"));
            throw ApiException.forbidden("没有停用账号的权限");
        }
        boolean targetIsSuperAdmin = users.rolesOf(actor.tenantId(), userId).contains(Roles.SUPER_ADMIN);
        if (targetIsSuperAdmin && !actor.superAdmin()) {
            audit.recordInNewTransaction(denied(actor, "USER_DISABLE", Long.toString(userId), "protected_role"));
            throw ApiException.forbidden("不能停用超级管理员");
        }
        if (actor.userId() == userId) {
            throw ApiException.unprocessable("不能停用自己的账号");
        }
        if (row.status() != 1) {
            throw ApiException.unprocessable("账号已停用");
        }
        int updated = users.disable(actor.tenantId(), userId, LocalDate.now(BUSINESS_ZONE));
        if (updated != 1) {
            throw ApiException.unprocessable("账号已停用");
        }
        audit.record(new AuditRecord(
                actor.tenantId(),
                actor.userId(),
                "USER_DISABLE",
                "user",
                Long.toString(userId),
                "SUCCESS",
                actor.dataScope().name(),
                Map.of(),
                null));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                sessions.revokeUser(actor.tenantId(), userId);
            }
        });
        UserRow disabled = users.find(actor.tenantId(), userId).orElseThrow();
        return UserResponse.from(disabled, users.rolesOf(actor.tenantId(), userId));
    }

    private List<Long> visibleDeptIds(TeamPrincipal actor) {
        if (actor.dataScope() != DataScope.DEPT_AND_SUB) {
            return List.of();
        }
        return depts.descendantIds(actor.tenantId(), actor.deptId());
    }

    private boolean canSee(TeamPrincipal actor, UserRow row) {
        return switch (actor.dataScope()) {
            case ALL -> true;
            case SELF -> row.id() == actor.userId();
            case DEPT_AND_SUB -> visibleDeptIds(actor).contains(row.deptId());
        };
    }

    private void hide(TeamPrincipal actor, long userId, String reason) {
        audit.recordInNewTransaction(denied(actor, "USER_READ", Long.toString(userId), reason));
        throw ApiException.notFound("用户不存在");
    }

    private static AuditRecord denied(TeamPrincipal actor, String action, String resourceId, String reason) {
        return new AuditRecord(
                actor.tenantId(),
                actor.userId(),
                action,
                "user",
                resourceId,
                "DENIED",
                actor.dataScope().name(),
                Map.of("reason", reason),
                null);
    }
}
