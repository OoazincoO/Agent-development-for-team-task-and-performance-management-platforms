package com.teamtask.app.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import javax.sql.DataSource;

final class RoleProvisioner {

    private static final Set<String> RESERVED = Set.of("app_rw", "app_owner", "auth_definer", "postgres");

    void ensure(DataSource dataSource, String loginRole, String password) {
        if (loginRole == null || !loginRole.matches("[a-z][a-z0-9_]{1,62}") || RESERVED.contains(loginRole)) {
            throw new IllegalStateException("APP_DB_USER must be a non-reserved login role name");
        }
        if (password == null || !password.matches("[A-Za-z0-9._-]{8,128}")) {
            throw new IllegalStateException("APP_DB_PASSWORD is required and must match [A-Za-z0-9._-]{8,128}");
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            ensureRole(connection, "app_owner", "NOLOGIN NOBYPASSRLS NOINHERIT");
            ensureRole(connection, "auth_definer", "NOLOGIN BYPASSRLS NOINHERIT");
            if (!exists(connection, "app_rw")) {
                execute(connection, "CREATE ROLE app_rw NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT");
            } else {
                execute(connection, "ALTER ROLE app_rw WITH NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT");
            }
            if (isSuperuser(connection, loginRole)) {
                throw new IllegalStateException("application login role must not be a superuser");
            }
            if (!exists(connection, loginRole)) {
                execute(connection, "CREATE ROLE " + loginRole
                        + " LOGIN NOSUPERUSER NOBYPASSRLS INHERIT PASSWORD '" + password + "'");
            } else {
                execute(connection, "ALTER ROLE " + loginRole
                        + " WITH LOGIN NOSUPERUSER NOBYPASSRLS INHERIT PASSWORD '" + password + "'");
            }
            execute(connection, "GRANT app_rw TO " + loginRole);
            execute(connection, "ALTER ROLE " + loginRole + " SET search_path = biz, audit, public");
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to provision database roles", ex);
        }
    }

    private static void ensureRole(Connection connection, String role, String attributes) throws SQLException {
        if (!exists(connection, role)) {
            execute(connection, "CREATE ROLE " + role + " " + attributes);
        } else {
            execute(connection, "ALTER ROLE " + role + " WITH " + attributes);
        }
    }

    private static boolean exists(Connection connection, String role) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT 1 FROM pg_roles WHERE rolname = ?")) {
            statement.setString(1, role);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean isSuperuser(Connection connection, String role) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT rolsuper FROM pg_roles WHERE rolname = ?")) {
            statement.setString(1, role);
            try (ResultSet rs = statement.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
