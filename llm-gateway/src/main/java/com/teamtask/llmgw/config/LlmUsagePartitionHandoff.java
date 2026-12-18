package com.teamtask.llmgw.config;

import org.flywaydb.core.Flyway;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * 后端先建好按月分区的 {@code obs.llm_usage} 时，网关 V1 的 {@code CREATE TABLE} 会因为表已存在而失败。
 * 已合入的 V1 不改、不跳过，启动代码里也不另写一份 llmgw 建表语句。
 * <p>
 * 只在 {@code llmgw.flyway_history_llmgw} 还没有成功的 V1，并且 {@code obs.llm_usage} 已经是分区表时：
 * 先拿数据库级咨询锁，把分区表改名为 {@code obs.llm_usage_hold}，并改掉会和 V1 撞名的索引，提交后再
 * {@code flyway.migrate()}。V1 建出空的最小表之后删掉它，再把分区表和索引改回原名。
 * 依赖分区表的视图按 OID 跟随表改名，这里不单独改视图。
 * <p>
 * 改名和 {@code flyway.migrate()} 不能放在同一个事务里：Flyway 会另取连接并自己提交。
 * 如果上次停在 hold 上，下次启动先恢复，再按上面的条件决定要不要重做。
 */
public final class LlmUsagePartitionHandoff {

    static final int LOCK_KEY_1 = 814204;
    static final int LOCK_KEY_2 = 1;

    private static final String[][] INDEX_NAMES = {
            {"idx_lu_trace", "idx_lu_trace_hold"},
            {"idx_lu_cfg", "idx_lu_cfg_hold"},
            // V1 的主键索引也叫 llm_usage_pkey。不改名的话，分区表让开之后 CREATE TABLE 仍会撞名。
            {"llm_usage_pkey", "llm_usage_pkey_hold"}
    };

    private LlmUsagePartitionHandoff() {
    }

    public static void migrate(DataSource dataSource, Flyway flyway) {
        migrate(dataSource, flyway, () -> { }, () -> { });
    }

    /**
     * 测试用来模拟提交改名之后、以及 V1 提交之后进程退出。回调抛出的异常会留下 hold。
     */
    static void migrate(DataSource dataSource, Flyway flyway, Runnable afterParkCommitted, Runnable afterFlyway) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            advisoryLock(connection);
            try {
                if (relationExists(connection, "llm_usage_hold")) {
                    restoreHold(connection);
                    assertRestoredPartition(connection);
                    connection.commit();
                }
                if (!gatewayV1Applied(connection) && "p".equals(relkind(connection, "llm_usage"))) {
                    parkPartitionedTable(connection);
                    connection.commit();
                    afterParkCommitted.run();
                    flyway.migrate();
                    afterFlyway.run();
                    restoreHold(connection);
                    assertRestoredPartition(connection);
                    connection.commit();
                } else {
                    flyway.migrate();
                }
            } catch (RuntimeException ex) {
                rollbackQuietly(connection);
                throw ex;
            } finally {
                advisoryUnlock(connection);
            }
        } catch (SQLException ex) {
            throw new IllegalStateException("处理 obs.llm_usage 分区表与网关 V1 的交接失败", ex);
        }
    }

    private static void parkPartitionedTable(Connection connection) throws SQLException {
        execute(connection, "ALTER TABLE obs.llm_usage RENAME TO llm_usage_hold");
        renameIndexes(connection, "llm_usage_hold", true);
    }

    private static void restoreHold(Connection connection) throws SQLException {
        if (!relationExists(connection, "llm_usage_hold")) {
            throw new IllegalStateException("要恢复的 obs.llm_usage_hold 不存在，拒绝启动");
        }
        String current = relkind(connection, "llm_usage");
        if (current != null) {
            if (!"r".equals(current)) {
                throw new IllegalStateException(
                        "obs.llm_usage_hold 还在，但 obs.llm_usage 不是未分区表，拒绝启动");
            }
            if (countRows(connection, "obs.llm_usage") != 0) {
                throw new IllegalStateException(
                        "obs.llm_usage_hold 还在，但未分区的 obs.llm_usage 不是空表，拒绝删除，拒绝启动");
            }
            execute(connection, "DROP TABLE obs.llm_usage");
        }
        renameIndexes(connection, "llm_usage_hold", false);
        execute(connection, "ALTER TABLE obs.llm_usage_hold RENAME TO llm_usage");
    }

    private static void assertRestoredPartition(Connection connection) throws SQLException {
        if (!"p".equals(relkind(connection, "llm_usage"))) {
            throw new IllegalStateException("恢复后 obs.llm_usage 不是分区表，拒绝启动");
        }
        boolean enabled = false;
        boolean forced = false;
        String owner = null;
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT c.relrowsecurity, c.relforcerowsecurity, pg_get_userbyid(c.relowner)
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage' AND c.relkind = 'p'
                """);
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) {
                enabled = rs.getBoolean(1);
                forced = rs.getBoolean(2);
                owner = rs.getString(3);
            }
        }
        if (!enabled || !forced) {
            throw new IllegalStateException(
                    "恢复后的 obs.llm_usage 必须 ENABLE 并且 FORCE ROW LEVEL SECURITY，拒绝启动");
        }
        if (!policyExists(connection, "tenant_isolation")) {
            throw new IllegalStateException("恢复后的 obs.llm_usage 缺少 tenant_isolation 策略，拒绝启动");
        }
        if (backendVersionApplied(connection, "205") && !"obs_owner".equals(owner)) {
            throw new IllegalStateException(
                    "后端历史表已有 V205，obs.llm_usage 的属主必须是 obs_owner，当前是 " + owner + "，拒绝启动");
        }
    }

    private static void renameIndexes(Connection connection, String table, boolean toHold) throws SQLException {
        for (String[] names : INDEX_NAMES) {
            String from = toHold ? names[0] : names[1];
            String to = toHold ? names[1] : names[0];
            String schema = indexSchema(connection, table, from);
            if (schema == null) {
                continue;
            }
            execute(connection, "ALTER INDEX " + ident(schema) + "." + ident(from) + " RENAME TO " + ident(to));
        }
    }

    private static void advisoryLock(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT pg_advisory_lock(?, ?)")) {
            ps.setInt(1, LOCK_KEY_1);
            ps.setInt(2, LOCK_KEY_2);
            ps.execute();
        }
        connection.commit();
    }

    private static void advisoryUnlock(Connection connection) {
        rollbackQuietly(connection);
        try (PreparedStatement ps = connection.prepareStatement("SELECT pg_advisory_unlock(?, ?)")) {
            ps.setInt(1, LOCK_KEY_1);
            ps.setInt(2, LOCK_KEY_2);
            ps.execute();
        } catch (SQLException ex) {
            throw new IllegalStateException("释放 obs.llm_usage 交接咨询锁失败", ex);
        }
        try {
            connection.commit();
        } catch (SQLException ex) {
            throw new IllegalStateException("释放 obs.llm_usage 交接咨询锁失败", ex);
        }
    }

    private static boolean gatewayV1Applied(Connection connection) throws SQLException {
        if (!regclassExists(connection, "llmgw.flyway_history_llmgw")) {
            return false;
        }
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("""
                     SELECT 1 FROM llmgw.flyway_history_llmgw
                     WHERE version = '1' AND success
                     """)) {
            return rs.next();
        }
    }

    private static boolean backendVersionApplied(Connection connection, String version) throws SQLException {
        if (!regclassExists(connection, "public.flyway_schema_history")) {
            return false;
        }
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT 1 FROM public.flyway_schema_history
                WHERE version = ? AND success
                """)) {
            ps.setString(1, version);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean policyExists(Connection connection, String policy) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT 1
                FROM pg_policy pol
                JOIN pg_class c ON c.oid = pol.polrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage' AND pol.polname = ?
                """)) {
            ps.setString(1, policy);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static boolean relationExists(Connection connection, String name) throws SQLException {
        return relkind(connection, name) != null;
    }

    private static String relkind(Connection connection, String name) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT c.relkind
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = ? AND c.relkind IN ('r', 'p')
                """)) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static String indexSchema(Connection connection, String table, String index) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("""
                SELECT n.nspname
                FROM pg_class ic
                JOIN pg_namespace n ON n.oid = ic.relnamespace
                JOIN pg_index i ON i.indexrelid = ic.oid
                JOIN pg_class tc ON tc.oid = i.indrelid
                JOIN pg_namespace tn ON tn.oid = tc.relnamespace
                WHERE tn.nspname = 'obs' AND tc.relname = ? AND ic.relname = ?
                """)) {
            ps.setString(1, table);
            ps.setString(2, index);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static long countRows(Connection connection, String table) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rs.next();
            return rs.getLong(1);
        }
    }

    private static boolean regclassExists(Connection connection, String name) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT to_regclass(?) IS NOT NULL")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getBoolean(1);
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static String ident(String name) {
        return "\"" + name.replace("\"", "\"\"") + "\"";
    }

    private static void rollbackQuietly(Connection connection) {
        try {
            if (!connection.getAutoCommit()) {
                connection.rollback();
            }
        } catch (SQLException ignored) {
            // 连接已经不可用时，会话结束会放开咨询锁。
        }
    }
}
