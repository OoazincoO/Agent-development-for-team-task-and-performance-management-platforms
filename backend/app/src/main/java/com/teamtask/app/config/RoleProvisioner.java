package com.teamtask.app.config;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

final class RoleProvisioner {

    void ensure(DataSource dataSource, String password) {
        if (password == null || !password.matches("[A-Za-z0-9._-]{8,128}")) {
            throw new IllegalStateException("APP_DB_PASSWORD must match [A-Za-z0-9._-]{8,128}");
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            if (!exists(connection, "app_owner")) {
                execute(connection, "CREATE ROLE app_owner NOLOGIN NOBYPASSRLS NOINHERIT");
            } else {
                execute(connection, "ALTER ROLE app_owner WITH NOLOGIN NOBYPASSRLS NOINHERIT");
            }
            if (!exists(connection, "auth_definer")) {
                execute(connection, "CREATE ROLE auth_definer NOLOGIN BYPASSRLS NOINHERIT");
            } else {
                execute(connection, "ALTER ROLE auth_definer WITH NOLOGIN BYPASSRLS NOINHERIT");
            }
            if (!exists(connection, "app_rw")) {
                execute(connection, "CREATE ROLE app_rw LOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT PASSWORD '" + password + "'");
            } else {
                execute(connection, "ALTER ROLE app_rw WITH LOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT PASSWORD '" + password + "'");
            }
            execute(connection, "ALTER ROLE app_rw SET search_path = biz, audit, public");
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to provision database roles", ex);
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

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }
}
