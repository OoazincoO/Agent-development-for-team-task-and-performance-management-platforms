package com.teamtask.aiassistant.security;

import java.util.List;
import java.util.Optional;

/**
 * 读取 #7 的账号与部门闭包。ai_rw 目前没有这些表的 SELECT，本接口不追加授权。
 * 生产上需要由 biz 表的属主授予：
 * USAGE ON SCHEMA biz；
 * SELECT (tenant_id, id, status, scope_ver, dept_id) ON biz.sys_user；
 * SELECT (tenant_id, ancestor_id, descendant_id, depth) ON biz.org_dept_closure；
 * SELECT (tenant_id, id, deleted) ON biz.org_dept。
 */
public interface ScopeDirectory {

    boolean userReadable();

    boolean closureReadable();

    Optional<AccountScope> load(long tenantId, long userId);

    Optional<Long> deptIdOf(long tenantId, long userId);

    List<Long> descendantDeptIds(long tenantId, long ancestorId);

    record AccountScope(int status, int scopeVer, long deptId) {
    }
}
