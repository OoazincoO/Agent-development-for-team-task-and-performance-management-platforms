package com.teamtask.llmgw.config;

import com.teamtask.llmgw.credential.CredentialAuditEvent;
import com.teamtask.llmgw.credential.JdbcCredentialAuditSink;
import com.teamtask.llmgw.usage.JdbcLlmUsageStore;
import com.teamtask.llmgw.usage.UsageDraft;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmgwRwLeastPrivilegeTest {

    private static final String SENTINEL = "LLMGWRW0000000000000000001";
    private static final String ROLE_PASSWORD = "llmgw-rw-test-only";

    private static EmbeddedPostgres postgres;

    @BeforeAll
    static void startPostgres() throws Exception {
        postgres = EmbeddedPostgres.builder().setPort(0).start();
    }

    @AfterAll
    static void stopPostgres() throws Exception {
        if (postgres != null) {
            postgres.close();
        }
    }

    @Test
    void llmgwRwHandoffWritesUsageAndAppendsCredentialAudit() throws Exception {
        DataSource admin = database("llmgw_rw_ok");
        LlmUsagePartitionHandoffTest.migrateBackend(admin, true);
        insertSentinel(admin);
        DataSource gateway = llmgw(admin);

        LlmUsagePartitionHandoff.migrate(gateway, GatewayFlyway.create(gateway));
        LlmUsagePartitionHandoff.migrate(gateway, GatewayFlyway.create(gateway));

        assertThat(query(admin, """
                SELECT c.relkind::text FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("p");
        assertThat(query(admin, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NULL THEN 'missing' ELSE 'present' END
                """)).containsExactly("missing");
        assertThat(query(admin, "SELECT pg_get_userbyid(c.relowner) FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'"))
                .containsExactly("obs_owner");

        new JdbcLlmUsageStore(new JdbcTemplate(gateway)).insert(usage("LLMGWRW0000000000000000002"));
        assertThat(query(admin, "SELECT count(*) FROM obs.llm_usage")).containsExactly("2");

        new JdbcCredentialAuditSink(new JdbcTemplate(gateway)).append(new CredentialAuditEvent(
                CredentialAuditEvent.CREATED, "SUCCESS", 42L, 1L, "wxyz", 8L, "trace-1", "req-1"));

        assertThatThrownBy(() -> {
            try (Connection connection = gateway.getConnection();
                 Statement statement = connection.createStatement()) {
                statement.execute("SELECT set_config('app.tenant_id', '1', false)");
                statement.executeQuery("SELECT 1 FROM audit.audit_log LIMIT 1");
            }
        }).hasMessageContaining("permission denied");
        execute(admin, "SELECT set_config('app.tenant_id', '1', false)");
        List<String> audit = query(admin, """
                SELECT action || ':' || result || ':' || detail::text || ':' || COALESCE(resource_id, '')
                FROM audit.audit_log
                WHERE tenant_id = 1
                """);
        assertThat(audit).hasSize(1);
        assertThat(audit.get(0)).contains("MODEL_KEY_CREATED:SUCCESS:")
                .contains("key_last4")
                .contains("wxyz")
                .contains(":8")
                .doesNotContain("sk-")
                .doesNotContain("ciphertext");
    }

    @Test
    void llmgwRwRefusesToDropWhenUsageTableIsNotEmpty() throws Exception {
        DataSource admin = database("llmgw_rw_rows");
        LlmUsagePartitionHandoffTest.migrateBackend(admin, true);
        DataSource gateway = llmgw(admin);
        execute(admin, "SELECT obs.park_llm_usage_for_gateway()");
        execute(gateway, """
                CREATE TABLE obs.llm_usage (id int);
                INSERT INTO obs.llm_usage (id) VALUES (7);
                """);
        assertThatThrownBy(() -> LlmUsagePartitionHandoff.migrate(gateway, GatewayFlyway.create(gateway)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不是空表")
                .hasMessageContaining("拒绝删除");
        assertThat(query(admin, "SELECT id::text FROM obs.llm_usage")).containsExactly("7");
        assertThat(query(admin, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NOT NULL THEN 'present' ELSE 'missing' END
                """)).containsExactly("present");
    }

    @Test
    void llmgwRwRefusesToDropWhenCurrentUsageIsPartitioned() throws Exception {
        DataSource admin = database("llmgw_rw_part");
        LlmUsagePartitionHandoffTest.migrateBackend(admin, true);
        insertSentinel(admin);
        execute(admin, "SELECT obs.park_llm_usage_for_gateway()");
        execute(admin, """
                CREATE TABLE obs.llm_usage (
                    started_at timestamptz NOT NULL,
                    tenant_id bigint NOT NULL
                ) PARTITION BY RANGE (started_at)
                """);
        execute(admin, "ALTER TABLE obs.llm_usage OWNER TO llmgw_rw");
        DataSource gateway = llmgw(admin);
        assertThatThrownBy(() -> LlmUsagePartitionHandoff.migrate(gateway, GatewayFlyway.create(gateway)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不是普通非分区表")
                .hasMessageContaining("拒绝删除");
        assertThat(query(admin, "SELECT count(*) FROM obs.llm_usage_hold")).containsExactly("1");
        assertThat(query(admin, """
                SELECT c.relkind::text FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("p");
    }

    @Test
    void llmgwRwSecondStartDoesNotDropRestoredPartitionWhenHoldIsMissing() throws Exception {
        DataSource admin = database("llmgw_rw_nohold");
        LlmUsagePartitionHandoffTest.migrateBackend(admin, true);
        insertSentinel(admin);
        DataSource gateway = llmgw(admin);
        LlmUsagePartitionHandoff.migrate(gateway, GatewayFlyway.create(gateway));
        new JdbcLlmUsageStore(new JdbcTemplate(gateway)).insert(usage("LLMGWRW0000000000000000003"));
        LlmUsagePartitionHandoff.migrate(gateway, GatewayFlyway.create(gateway));
        assertThat(query(admin, "SELECT count(*) FROM obs.llm_usage")).containsExactly("2");
        assertThat(query(admin, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NULL THEN 'missing' ELSE 'present' END
                """)).containsExactly("missing");
        assertThat(query(admin, """
                SELECT c.relkind::text FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("p");
    }

    private static com.teamtask.llmgw.usage.LlmUsageRecord usage(String requestId) {
        return new UsageDraft()
                .request(requestId, 1L, null, null, null, "DECOMPOSE")
                .models("chat", "chat", "deepseek-flash", "DISABLED", 1)
                .call("MOCK", "OFF_PEAK", "USER", null, "MANUAL")
                .tokens(0, 0, 0, null, false, false)
                .outcome(1, true, false, null, null, BigDecimal.ZERO, "OK", null, null, 1,
                        Instant.parse("2026-12-15T00:00:00Z"))
                .build();
    }

    private static void insertSentinel(DataSource database) throws Exception {
        execute(database, """
                INSERT INTO obs.llm_usage (
                    gateway_request_id, tenant_id, feature, model_requested, logical_model,
                    model_config_version, call_mode, trigger_type, quota_pool, duration_ms, status, started_at)
                VALUES (
                    '%s', 1, 'DECOMPOSE', 'chat', 'CHAT',
                    1, 'LIVE', 'USER', 'MANUAL', 1, 'OK', TIMESTAMPTZ '2026-12-15 08:00:00+08')
                """.formatted(SENTINEL));
    }

    private static DataSource llmgw(DataSource admin) throws Exception {
        execute(admin, "ALTER ROLE llmgw_rw LOGIN PASSWORD '" + ROLE_PASSWORD + "'");
        String url;
        try (Connection connection = admin.getConnection()) {
            url = connection.getMetaData().getURL();
        }
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl(url);
        dataSource.setUser("llmgw_rw");
        dataSource.setPassword(ROLE_PASSWORD);
        return dataSource;
    }

    private static DataSource database(String name) throws Exception {
        try (Connection connection = postgres.getPostgresDatabase().getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        }
        return postgres.getDatabase("postgres", name);
    }

    private static void execute(DataSource database, String sql) throws Exception {
        try (Connection connection = database.getConnection();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static List<String> query(DataSource database, String sql) throws Exception {
        try (Connection connection = database.getConnection();
             Statement statement = connection.createStatement();
             var result = statement.executeQuery(sql)) {
            List<String> rows = new ArrayList<>();
            int columns = result.getMetaData().getColumnCount();
            while (result.next()) {
                if (columns == 1) {
                    rows.add(result.getString(1));
                } else {
                    List<String> parts = new ArrayList<>();
                    for (int i = 1; i <= columns; i++) {
                        parts.add(result.getString(i));
                    }
                    rows.add(String.join(":", parts));
                }
            }
            return rows;
        }
    }
}
