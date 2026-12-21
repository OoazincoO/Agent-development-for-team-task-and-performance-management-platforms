package com.teamtask.aiassistant.security;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class JdbcScopeDirectory implements ScopeDirectory {

    private final JdbcTemplate jdbc;
    private final TransactionTemplate requiresNew;

    public JdbcScopeDirectory(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        this.jdbc = jdbc;
        this.requiresNew = new TransactionTemplate(transactions);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Override
    public boolean userReadable() {
        return columns("biz.sys_user", "tenant_id", "id", "status", "scope_ver", "dept_id");
    }

    @Override
    public boolean closureReadable() {
        return columns("biz.org_dept_closure", "tenant_id", "ancestor_id", "descendant_id", "depth")
                && columns("biz.org_dept", "tenant_id", "id", "deleted");
    }

    @Override
    public Optional<AccountScope> load(long tenantId, long userId) {
        if (!userReadable()) {
            return Optional.empty();
        }
        return requiresNew.execute(status -> {
            bind(tenantId);
            List<AccountScope> rows = jdbc.query(
                    """
                    SELECT status, scope_ver, dept_id
                    FROM biz.sys_user
                    WHERE tenant_id = ? AND id = ?
                    """,
                    (rs, row) -> new AccountScope(rs.getInt("status"), rs.getInt("scope_ver"), rs.getLong("dept_id")),
                    tenantId, userId);
            return rows.stream().findFirst();
        });
    }

    @Override
    public Optional<Long> deptIdOf(long tenantId, long userId) {
        return load(tenantId, userId).map(AccountScope::deptId);
    }

    @Override
    public List<Long> descendantDeptIds(long tenantId, long ancestorId) {
        if (!closureReadable()) {
            return List.of();
        }
        return requiresNew.execute(status -> {
            bind(tenantId);
            return jdbc.query(
                    """
                    SELECT c.descendant_id
                    FROM biz.org_dept_closure c
                    JOIN biz.org_dept d ON d.tenant_id = c.tenant_id AND d.id = c.descendant_id
                    WHERE c.tenant_id = ? AND c.ancestor_id = ? AND d.deleted = false
                    ORDER BY c.depth, c.descendant_id
                    """,
                    (rs, row) -> rs.getLong(1),
                    tenantId, ancestorId);
        });
    }

    private void bind(long tenantId) {
        jdbc.queryForObject("SELECT set_config('app.tenant_id', ?, true)", String.class, Long.toString(tenantId));
    }

    private boolean columns(String table, String... names) {
        Boolean present = jdbc.queryForObject("SELECT to_regclass(?) IS NOT NULL", Boolean.class, table);
        if (!Boolean.TRUE.equals(present)) {
            return false;
        }
        for (String name : names) {
            Boolean allowed = jdbc.queryForObject(
                    "SELECT has_column_privilege(current_user, ?, ?, 'SELECT')",
                    Boolean.class, table, name);
            if (!Boolean.TRUE.equals(allowed)) {
                return false;
            }
        }
        return true;
    }
}
