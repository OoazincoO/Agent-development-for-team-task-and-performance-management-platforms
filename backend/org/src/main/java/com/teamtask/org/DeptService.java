package com.teamtask.org;

import com.teamtask.common.audit.AuditRecord;
import com.teamtask.common.audit.AuditSink;
import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.teamtask.common.security.DataScope;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.TeamPrincipal;
import com.teamtask.common.web.PageResponse;
import com.teamtask.common.web.Pages;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

@Service
public class DeptService {

    public static final int MAX_PARENT_DEPTH = 4;

    private final DeptRepository depts;
    private final AuditSink audit;
    private final SnowflakeIdGenerator ids;

    public DeptService(DeptRepository depts, AuditSink audit, SnowflakeIdGenerator ids) {
        this.depts = depts;
        this.audit = audit;
        this.ids = ids;
    }

    @Transactional
    public PageResponse<DeptResponse> list(TeamPrincipal actor, int page, int size) {
        Pages.Window window = Pages.of(page, size);
        if (!actor.hasPermission(Permissions.DEPT_READ)) {
            audit.recordInNewTransaction(denied(actor, null, "missing_permission"));
            throw ApiException.forbidden("没有查看部门的权限");
        }
        List<Long> visible = visibleIds(actor);
        List<DeptResponse> items = depts.list(actor.tenantId(), visible, window.offset(), window.size()).stream()
                .map(DeptResponse::from)
                .toList();
        return new PageResponse<>(items, depts.count(actor.tenantId(), visible));
    }

    @Transactional
    public DeptResponse get(TeamPrincipal actor, long id) {
        DeptRow row = depts.find(actor.tenantId(), id).filter(dept -> !dept.deleted()).orElse(null);
        if (row == null || !canSee(actor, row.id())) {
            deny(actor, Long.toString(id), row == null ? "not_found" : "out_of_scope");
        }
        if (!actor.hasPermission(Permissions.DEPT_READ)) {
            audit.recordInNewTransaction(denied(actor, Long.toString(id), "missing_permission"));
            throw ApiException.forbidden("没有查看部门的权限");
        }
        return DeptResponse.from(row);
    }

    @Transactional
    public DeptResponse create(TeamPrincipal actor, String name, Long parentId) {
        String trimmed = name == null ? "" : name.trim();
        if (trimmed.isEmpty() || trimmed.length() > 100) {
            throw ApiException.badRequest(ErrorCode.VALIDATION_ERROR, "部门名称长度必须在 1 到 100 之间");
        }
        if (!actor.hasPermission(Permissions.DEPT_WRITE)) {
            audit.recordInNewTransaction(denied(actor, null, "missing_permission"));
            throw ApiException.forbidden("没有创建部门的权限");
        }
        if (parentId != null) {
            DeptRow parent = depts.find(actor.tenantId(), parentId).filter(dept -> !dept.deleted()).orElse(null);
            if (parent == null || !canSee(actor, parent.id())) {
                deny(actor, parentId.toString(), parent == null ? "not_found" : "out_of_scope");
            }
            if (depts.depthOf(actor.tenantId(), parentId) >= MAX_PARENT_DEPTH) {
                throw ApiException.unprocessable("部门层级不能超过 5 级");
            }
        }
        long id = ids.next();
        depts.insert(actor.tenantId(), id, parentId, trimmed);
        audit.record(new AuditRecord(
                actor.tenantId(),
                actor.userId(),
                "DEPT_CREATE",
                "dept",
                Long.toString(id),
                "SUCCESS",
                actor.dataScope().name(),
                Map.of("parentId", parentId == null ? "" : Long.toString(parentId)),
                null));
        return DeptResponse.from(depts.find(actor.tenantId(), id).orElseThrow());
    }

    private List<Long> visibleIds(TeamPrincipal actor) {
        if (actor.dataScope() == DataScope.ALL) {
            return null;
        }
        if (actor.dataScope() == DataScope.SELF) {
            return List.of(actor.deptId());
        }
        return depts.descendantIds(actor.tenantId(), actor.deptId());
    }

    private boolean canSee(TeamPrincipal actor, long deptId) {
        List<Long> visible = visibleIds(actor);
        return visible == null || visible.contains(deptId);
    }

    private void deny(TeamPrincipal actor, String resourceId, String reason) {
        audit.recordInNewTransaction(denied(actor, resourceId, reason));
        throw ApiException.notFound("部门不存在");
    }

    private static AuditRecord denied(TeamPrincipal actor, String resourceId, String reason) {
        return new AuditRecord(
                actor.tenantId(),
                actor.userId(),
                "DEPT_READ",
                "dept",
                resourceId,
                "DENIED",
                actor.dataScope().name(),
                Map.of("reason", reason),
                null);
    }
}
