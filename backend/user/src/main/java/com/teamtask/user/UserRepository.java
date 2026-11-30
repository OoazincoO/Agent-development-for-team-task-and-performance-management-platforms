package com.teamtask.user;

import com.teamtask.common.security.BuiltinRoles;
import com.teamtask.common.security.DataScope;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Date;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Repository
@Transactional
public class UserRepository {

    private final JdbcTemplate jdbc;

    public UserRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void insertTenant(long tenantId, String code, String name) {
        jdbc.update(
                """
                INSERT INTO biz.tenant (id, tenant_id, code, name, status)
                VALUES (?, ?, ?, ?, 1)
                """,
                tenantId, tenantId, code, name);
    }

    public void seedBuiltinPermissions(long tenantId) {
        for (BuiltinRoles.Grant grant : BuiltinRoles.GRANTS) {
            for (String permission : grant.permissions()) {
                jdbc.update(
                        """
                        INSERT INTO biz.role_permission (tenant_id, role_code, permission)
                        VALUES (?, ?, ?)
                        ON CONFLICT DO NOTHING
                        """,
                        tenantId, grant.roleCode(), permission);
            }
        }
    }

    public void insertUser(
            long tenantId,
            long userId,
            byte[] emailHmac,
            byte[] emailEnc,
            String name,
            String passwordHash,
            long deptId,
            boolean platformAdmin,
            boolean totpEnabled,
            byte[] totpSecretEnc,
            LocalDate joinedAt) {
        jdbc.update(
                """
                INSERT INTO biz.sys_user (
                    tenant_id, id, email_hmac, email_enc, name, password_hash, dept_id,
                    status, scope_ver, totp_enabled, totp_secret_enc, platform_admin, joined_at
                ) VALUES (?, ?, ?, ?, ?, ?, ?, 1, 1, ?, ?, ?, ?)
                """,
                tenantId, userId, emailHmac, emailEnc, name, passwordHash, deptId,
                totpEnabled, totpSecretEnc, platformAdmin, Date.valueOf(joinedAt));
    }

    public void insertRole(long tenantId, long userId, String roleCode) {
        jdbc.update(
                """
                INSERT INTO biz.user_role (tenant_id, user_id, role_code)
                VALUES (?, ?, ?)
                """,
                tenantId, userId, roleCode);
    }

    public Optional<UserRow> find(long tenantId, long userId) {
        List<UserRow> rows = jdbc.query(
                """
                SELECT id, tenant_id, dept_id, name, status, scope_ver, platform_admin
                FROM biz.sys_user
                WHERE tenant_id = ? AND id = ?
                """,
                (rs, rowNum) -> mapRow(rs),
                tenantId, userId);
        return rows.stream().findFirst();
    }

    public List<String> rolesOf(long tenantId, long userId) {
        return jdbc.query(
                """
                SELECT role_code FROM biz.user_role
                WHERE tenant_id = ? AND user_id = ?
                ORDER BY role_code
                """,
                (rs, rowNum) -> rs.getString(1),
                tenantId, userId);
    }

    public List<String> permissionsOf(long tenantId, long userId) {
        return jdbc.query(
                """
                SELECT DISTINCT rp.permission
                FROM biz.user_role ur
                JOIN biz.role_permission rp
                  ON rp.tenant_id = ur.tenant_id AND rp.role_code = ur.role_code
                WHERE ur.tenant_id = ? AND ur.user_id = ?
                ORDER BY rp.permission
                """,
                (rs, rowNum) -> rs.getString(1),
                tenantId, userId);
    }

    public List<UserRow> list(long tenantId, DataScope scope, long actorId, List<Long> deptIds, int offset, int limit) {
        Filter filter = filter(tenantId, scope, actorId, deptIds);
        if (filter.empty()) {
            return List.of();
        }
        String sql = """
                SELECT u.id, u.tenant_id, u.dept_id, u.name, u.status, u.scope_ver, u.platform_admin
                FROM biz.sys_user u
                WHERE %s
                ORDER BY u.id
                LIMIT ? OFFSET ?
                """.formatted(filter.sql());
        List<Object> args = new ArrayList<>(filter.args());
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql, (rs, rowNum) -> mapRow(rs), args.toArray());
    }

    public long count(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        Filter filter = filter(tenantId, scope, actorId, deptIds);
        if (filter.empty()) {
            return 0;
        }
        Long total = jdbc.queryForObject(
                "SELECT count(*) FROM biz.sys_user u WHERE " + filter.sql(),
                Long.class,
                filter.args().toArray());
        return total == null ? 0 : total;
    }

    public int disable(long tenantId, long userId, LocalDate leftAt) {
        return jdbc.update(
                """
                UPDATE biz.sys_user
                SET status = 2, left_at = ?, scope_ver = scope_ver + 1
                WHERE tenant_id = ? AND id = ? AND status = 1
                """,
                Date.valueOf(leftAt), tenantId, userId);
    }

    private static UserRow mapRow(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new UserRow(
                rs.getLong("id"),
                rs.getLong("tenant_id"),
                rs.getLong("dept_id"),
                rs.getString("name"),
                rs.getInt("status"),
                rs.getInt("scope_ver"),
                rs.getBoolean("platform_admin"));
    }

    private static Filter filter(long tenantId, DataScope scope, long actorId, List<Long> deptIds) {
        StringBuilder sql = new StringBuilder("u.tenant_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(tenantId);
        switch (scope) {
            case ALL -> {
                return new Filter(sql.toString(), args, false);
            }
            case SELF -> {
                sql.append(" AND u.id = ?");
                args.add(actorId);
                return new Filter(sql.toString(), args, false);
            }
            case DEPT_AND_SUB -> {
                if (deptIds == null || deptIds.isEmpty()) {
                    return new Filter(sql.toString(), args, true);
                }
                sql.append(" AND u.dept_id IN (");
                sql.append(String.join(",", deptIds.stream().map(id -> "?").toList()));
                sql.append(")");
                args.addAll(deptIds);
                return new Filter(sql.toString(), args, false);
            }
        }
        return new Filter(sql.toString(), args, true);
    }

    private record Filter(String sql, List<Object> args, boolean empty) {
    }
}
