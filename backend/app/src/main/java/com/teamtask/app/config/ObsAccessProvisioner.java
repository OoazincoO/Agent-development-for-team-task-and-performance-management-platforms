package com.teamtask.app.config;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

/**
 * 已合并的 V202–V207 把 obs 表授给 tpm_app，没有授给运行时角色 app_rw。
 * 不改已合并迁移，启动时在 Flyway 之后补上统计服务读写所需的最小权限。
 */
final class ObsAccessProvisioner {

    void grant(DataSource migrator) {
        try (Connection connection = migrator.getConnection();
             Statement statement = connection.createStatement()) {
            if (!schemaExists(statement)) {
                return;
            }
            statement.execute("GRANT USAGE ON SCHEMA obs TO app_rw");
            grantIfPresent(statement, "obs.biz_event", "SELECT, INSERT", true);
            grantIfPresent(statement, "obs.llm_usage", "SELECT", true);
            grantIfPresent(statement, "obs.ai_trace", "SELECT", true);
            grantIfPresent(statement, "obs.v_llm_real_model_call", "SELECT", false);
        } catch (SQLException ex) {
            throw new IllegalStateException("failed to grant obs access to app_rw", ex);
        }
    }

    private static boolean schemaExists(Statement statement) throws SQLException {
        try (ResultSet rs = statement.executeQuery("SELECT 1 FROM pg_namespace WHERE nspname = 'obs'")) {
            return rs.next();
        }
    }

    private static void grantIfPresent(Statement statement, String table, String privileges, boolean partitions)
            throws SQLException {
        boolean present;
        try (ResultSet rs = statement.executeQuery("SELECT to_regclass('" + table + "') IS NOT NULL")) {
            present = rs.next() && rs.getBoolean(1);
        }
        if (!present) {
            return;
        }
        statement.execute("GRANT " + privileges + " ON TABLE " + table + " TO app_rw");
        if (!partitions) {
            return;
        }
        List<String> children = new ArrayList<>();
        try (ResultSet rs = statement.executeQuery(
                "SELECT inhrelid::regclass::text FROM pg_inherits WHERE inhparent = '" + table + "'::regclass")) {
            while (rs.next()) {
                children.add(rs.getString(1));
            }
        }
        for (String child : children) {
            statement.execute("GRANT " + privileges + " ON TABLE " + child + " TO app_rw");
        }
    }
}
