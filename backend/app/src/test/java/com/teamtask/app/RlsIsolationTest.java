package com.teamtask.app;

import com.teamtask.common.security.DataScope;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.user.AccountProvisioner;
import com.teamtask.user.UserRepository;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RlsIsolationTest extends AbstractIntegrationTest {

    @Autowired
    private DataSource dataSource;
    @Autowired
    @Qualifier("migratorDataSource")
    private DataSource migrator;
    @Autowired
    private UserRepository users;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private AccountProvisioner provisioner;

    private DirectorySeed left;
    private DirectorySeed right;

    @BeforeAll
    void seed() {
        left = DirectorySeed.create(provisioner, "rlsleft");
        right = DirectorySeed.create(provisioner, "rlsright");
    }

    @Test
    void rowLevelSecurityHidesOtherTenantsWithoutApplicationFilter() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setTenant(connection, left.tenantId);
            List<Long> seen = new ArrayList<>();
            try (Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT tenant_id, id FROM biz.sys_user")) {
                while (rs.next()) {
                    seen.add(rs.getLong("tenant_id"));
                }
            }
            assertThat(seen).isNotEmpty().allMatch(id -> id == left.tenantId);
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT count(*) FROM biz.sys_user WHERE tenant_id = ?")) {
                statement.setLong(1, right.tenantId);
                try (ResultSet rs = statement.executeQuery()) {
                    assertThat(rs.next()).isTrue();
                    assertThat(rs.getLong(1)).isZero();
                }
            }
            connection.rollback();
        }
    }

    @Test
    void crossTenantInsertIsRejectedByRls() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setTenant(connection, left.tenantId);
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO biz.role_permission (tenant_id, role_code, permission) VALUES (?, 'EMPLOYEE', 'user:read')")) {
                statement.setLong(1, right.tenantId);
                assertThatThrownBy(statement::executeUpdate)
                        .isInstanceOf(SQLException.class)
                        .extracting(ex -> ((SQLException) ex).getSQLState())
                        .isEqualTo("42501");
            }
            connection.rollback();
        }
    }

    @Test
    void missingTenantContextFailsTheQuery() throws Exception {
        TenantContext.clear();
        assertThatThrownBy(() -> transactionTemplate.execute(status ->
                users.count(left.tenantId, DataScope.ALL, left.adminId, List.of())))
                .satisfies(ex -> assertThat(sqlState(ex)).isIn("42704", "22P02"));

        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        try (Connection fresh = DriverManager.getConnection(
                hikari.getJdbcUrl(), hikari.getUsername(), hikari.getPassword())) {
            fresh.setAutoCommit(false);
            assertThatThrownBy(() -> fresh.createStatement().executeQuery("SELECT count(*) FROM biz.sys_user"))
                    .isInstanceOf(SQLException.class)
                    .extracting(ex -> ((SQLException) ex).getSQLState())
                    .isEqualTo("42704");
            fresh.rollback();
        }
    }

    @Test
    void applicationTransactionBindsTenantAndAuditCannotBeUpdated() throws Exception {
        TenantContext.set(left.tenantId);
        try {
            Long count = transactionTemplate.execute(status ->
                    users.count(left.tenantId, DataScope.ALL, left.adminId, List.of()));
            assertThat(count).isEqualTo(4L);
        } finally {
            TenantContext.clear();
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setTenant(connection, left.tenantId);
            assertThatThrownBy(() -> connection.createStatement()
                    .executeUpdate("UPDATE audit.audit_log SET action = 'tamper'"))
                    .isInstanceOf(SQLException.class)
                    .extracting(ex -> ((SQLException) ex).getSQLState())
                    .isEqualTo("42501");
            connection.rollback();
        }
    }

    @Test
    void rolesPoliciesAndVectorMatchTheSecurityBaseline() throws Exception {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT current_user")) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("app_login");
        }
        try (Connection connection = migrator.getConnection();
             Statement statement = connection.createStatement()) {
            try (ResultSet rs = statement.executeQuery("""
                    SELECT rolname, rolsuper, rolbypassrls, rolcanlogin
                    FROM pg_roles
                    WHERE rolname IN ('app_rw', 'app_owner', 'auth_definer')
                    ORDER BY rolname
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("rolname")).isEqualTo("app_owner");
                assertThat(rs.getBoolean("rolsuper")).isFalse();
                assertThat(rs.getBoolean("rolbypassrls")).isFalse();
                assertThat(rs.getBoolean("rolcanlogin")).isFalse();
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("rolname")).isEqualTo("app_rw");
                assertThat(rs.getBoolean("rolsuper")).isFalse();
                assertThat(rs.getBoolean("rolbypassrls")).isFalse();
                assertThat(rs.getBoolean("rolcanlogin")).isFalse();
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("rolname")).isEqualTo("auth_definer");
                assertThat(rs.getBoolean("rolbypassrls")).isTrue();
                assertThat(rs.getBoolean("rolcanlogin")).isFalse();
            }
            try (ResultSet rs = statement.executeQuery("""
                    SELECT pg_has_role('app_rw', 'app_owner', 'member') AS owner_member,
                           pg_has_role('app_rw', 'auth_definer', 'member') AS definer_member
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean("owner_member")).isFalse();
                assertThat(rs.getBoolean("definer_member")).isFalse();
            }
            try (ResultSet rs = statement.executeQuery("""
                    SELECT rolsuper, rolbypassrls, rolcanlogin
                    FROM pg_roles WHERE rolname = 'app_login'
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean("rolsuper")).isFalse();
                assertThat(rs.getBoolean("rolbypassrls")).isFalse();
                assertThat(rs.getBoolean("rolcanlogin")).isTrue();
            }
            try (ResultSet rs = statement.executeQuery("""
                    SELECT pg_has_role('app_login', 'app_rw', 'member') AS app_member,
                           pg_has_role('app_login', 'app_owner', 'member') AS owner_member,
                           pg_has_role('app_login', 'auth_definer', 'member') AS definer_member
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean("app_member")).isTrue();
                assertThat(rs.getBoolean("owner_member")).isFalse();
                assertThat(rs.getBoolean("definer_member")).isFalse();
            }
            try (ResultSet rs = statement.executeQuery("""
                    SELECT c.relname, c.relrowsecurity, c.relforcerowsecurity, r.rolname AS owner
                    FROM pg_class c
                    JOIN pg_namespace n ON n.oid = c.relnamespace
                    JOIN pg_roles r ON r.oid = c.relowner
                    WHERE n.nspname = 'biz' AND c.relkind = 'r' AND c.relname = 'sys_user'
                    """)) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean("relrowsecurity")).isTrue();
                assertThat(rs.getBoolean("relforcerowsecurity")).isTrue();
                assertThat(rs.getString("owner")).isEqualTo("app_owner");
            }
            try (ResultSet rs = statement.executeQuery("""
                    SELECT qual, with_check FROM pg_policies WHERE policyname = 'tenant_isolation'
                    """)) {
                assertThat(rs.next()).isTrue();
                do {
                    String qual = rs.getString("qual") + rs.getString("with_check");
                    assertThat(qual).contains("current_setting('app.tenant_id'");
                    assertThat(qual).doesNotContain("missing_ok");
                    assertThat(qual).doesNotContain(", true");
                } while (rs.next());
            }
            try (ResultSet rs = statement.executeQuery(
                    "SELECT extname FROM pg_extension WHERE extname = 'vector'")) {
                assertThat(rs.next()).isTrue();
            }
        }
    }

    private static void setTenant(Connection connection, long tenantId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT set_config('app.tenant_id', ?, true)")) {
            statement.setString(1, Long.toString(tenantId));
            statement.execute();
        }
    }

    private static String sqlState(Throwable error) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql) {
                return sql.getSQLState();
            }
        }
        return "";
    }
}
