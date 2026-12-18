package com.teamtask.llmgw.config;

import com.teamtask.llmgw.usage.JdbcLlmUsageStore;
import com.teamtask.llmgw.usage.UsageDraft;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LlmUsagePartitionHandoffTest {

    private static final String REF = "origin/feat/metrics-migrations-move";
    private static final String MIGRATION_PREFIX = "backend/app/src/main/resources/db/migration/";
    private static final String SENTINEL = "HOLDTEST000000000000000001";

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
    void usageTableStoresUppercaseLogicalModelAndLeavesMockCallMode() throws Exception {
        DataSource database = database("logical_model");
        LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database));
        JdbcLlmUsageStore store = new JdbcLlmUsageStore(new JdbcTemplate(database));
        store.insert(usage("ABCDEFGHIJKLMNOPQRSTUVWX01", "chat"));
        store.insert(usage("ABCDEFGHIJKLMNOPQRSTUVWX02", "reasoner"));
        store.insert(usage("ABCDEFGHIJKLMNOPQRSTUVWX03", "rule_template"));

        assertThat(query(database, """
                SELECT logical_model || ':' || call_mode || ':' || model_final
                FROM obs.llm_usage ORDER BY gateway_request_id
                """)).containsExactly("CHAT:MOCK:chat", "REASONER:MOCK:reasoner", "RULE_TEMPLATE:MOCK:rule_template");
    }

    @Test
    void gatewayThenBackendThenGatewayAgainKeepsThePartitionAndTheRow() throws Exception {
        DataSource database = database("gateway_first");
        LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database));
        new JdbcLlmUsageStore(new JdbcTemplate(database)).insert(usage(SENTINEL, "chat"));
        assertThat(query(database, "SELECT logical_model, call_mode FROM obs.llm_usage")).containsExactly("CHAT", "MOCK");

        migrateBackend(database, false);
        LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database));

        assertPartitionPreserved(database, "CHAT", "MOCK");
        assertThat(query(database, "SELECT count(*) FROM llmgw.flyway_history_llmgw WHERE version = '1' AND success"))
                .containsExactly("1");
    }

    @Test
    void backendThenGatewayPreservesPartitionRlsAndSurvivesASecondStart() throws Exception {
        DataSource database = database("backend_first");
        migrateBackend(database, true);
        insertSentinel(database);
        assertThat(owner(database)).isEqualTo("obs_owner");

        LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database));
        LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database));

        assertPartitionPreserved(database, "CHAT", "LIVE");
        assertThat(owner(database)).isEqualTo("obs_owner");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('llmgw.model_credential') IS NOT NULL THEN 'present' ELSE 'missing' END
                """)).containsExactly("present");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NULL THEN 'missing' ELSE 'present' END
                """)).containsExactly("missing");
        assertThat(query(database, """
                SELECT count(*) FROM pg_indexes
                WHERE schemaname = 'obs' AND tablename = 'llm_usage'
                  AND indexname IN ('idx_lu_trace', 'idx_lu_cfg', 'llm_usage_pkey')
                """)).containsExactly("3");
    }

    @Test
    void repeatedGatewayStartOnAnEmptyDatabaseAppliesV1Once() throws Exception {
        DataSource database = database("gateway_twice");
        Flyway flyway = GatewayFlyway.create(database);
        LlmUsagePartitionHandoff.migrate(database, flyway);
        LlmUsagePartitionHandoff.migrate(database, flyway);
        assertThat(query(database, """
                SELECT c.relkind::text FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("r");
        assertThat(query(database, "SELECT count(*) FROM llmgw.flyway_history_llmgw WHERE version = '1' AND success"))
                .containsExactly("1");
    }

    @Test
    void refusesToDropUnpartitionedUsageThatAlreadyHasRows() throws Exception {
        DataSource database = database("usage_has_rows");
        execute(database, """
                CREATE SCHEMA obs;
                CREATE TABLE obs.llm_usage_hold (id int);
                CREATE TABLE obs.llm_usage (id int);
                INSERT INTO obs.llm_usage (id) VALUES (7);
                """);
        assertThatThrownBy(() -> LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("不是空表")
                .hasMessageContaining("拒绝删除");
        assertThat(query(database, "SELECT id::text FROM obs.llm_usage")).containsExactly("7");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NOT NULL THEN 'present' ELSE 'missing' END
                """)).containsExactly("present");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('llmgw.flyway_history_llmgw') IS NULL THEN 'missing' ELSE 'present' END
                """)).containsExactly("missing");
    }

    @Test
    void startupRestoresAHoldLeftBeforeFlyway() throws Exception {
        DataSource database = database("hold_before");
        migrateBackend(database, true);
        insertSentinel(database);
        Flyway flyway = GatewayFlyway.create(database);
        assertThatThrownBy(() -> LlmUsagePartitionHandoff.migrate(database, flyway,
                () -> { throw new IllegalStateException("parked"); }, () -> { }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("parked");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NOT NULL THEN 'present' ELSE 'missing' END
                """)).containsExactly("present");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('obs.llm_usage') IS NULL THEN 'missing' ELSE 'present' END
                """)).containsExactly("missing");

        LlmUsagePartitionHandoff.migrate(database, flyway);
        assertPartitionPreserved(database, "CHAT", "LIVE");
    }

    @Test
    void startupRestoresAHoldLeftAfterV1AndDropsOnlyTheEmptyTable() throws Exception {
        DataSource database = database("hold_after");
        migrateBackend(database, true);
        insertSentinel(database);
        Flyway flyway = GatewayFlyway.create(database);
        assertThatThrownBy(() -> LlmUsagePartitionHandoff.migrate(database, flyway,
                () -> { }, () -> { throw new IllegalStateException("after-v1"); }))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("after-v1");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NOT NULL THEN 'present' ELSE 'missing' END
                """)).containsExactly("present");
        assertThat(query(database, """
                SELECT c.relkind::text FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("r");
        assertThat(query(database, "SELECT count(*) FROM obs.llm_usage")).containsExactly("0");
        assertThat(query(database, "SELECT count(*) FROM llmgw.flyway_history_llmgw WHERE version = '1' AND success"))
                .containsExactly("1");

        LlmUsagePartitionHandoff.migrate(database, flyway);
        assertPartitionPreserved(database, "CHAT", "LIVE");
        assertThat(query(database, "SELECT count(*) FROM obs.v_llm_real_model_call")).containsExactly("1");
    }

    @Test
    void beforeV205ANonOwnerMigrationUserDoesNotBlockStartup() throws Exception {
        DataSource database = database("before_v205");
        migrateBackend(database, false);
        insertSentinel(database);
        assertThat(owner(database)).isNotEqualTo("obs_owner");
        LlmUsagePartitionHandoff.migrate(database, GatewayFlyway.create(database));
        assertPartitionPreserved(database, "CHAT", "LIVE");
        assertThat(owner(database)).isNotEqualTo("obs_owner");
    }

    @Test
    void afterV205WrongOwnerRefusesStartupUntilItIsObsOwner() throws Exception {
        DataSource database = database("wrong_owner");
        migrateBackend(database, true);
        insertSentinel(database);
        execute(database, "ALTER TABLE obs.llm_usage OWNER TO CURRENT_USER");
        Flyway flyway = GatewayFlyway.create(database);
        assertThatThrownBy(() -> LlmUsagePartitionHandoff.migrate(database, flyway))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("obs_owner");
        assertThat(query(database, """
                SELECT CASE WHEN to_regclass('obs.llm_usage_hold') IS NOT NULL THEN 'present' ELSE 'missing' END
                """)).containsExactly("present");

        execute(database, "ALTER TABLE obs.llm_usage_hold OWNER TO obs_owner");
        LlmUsagePartitionHandoff.migrate(database, flyway);
        assertPartitionPreserved(database, "CHAT", "LIVE");
        assertThat(owner(database)).isEqualTo("obs_owner");
    }

    private static com.teamtask.llmgw.usage.LlmUsageRecord usage(String requestId, String logical) {
        return new UsageDraft()
                .request(requestId, 1L, null, null, null, "DECOMPOSE")
                .models(logical, logical, "deepseek-flash", "DISABLED", 1)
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

    private static void assertPartitionPreserved(DataSource database, String logical, String callMode) throws Exception {
        assertThat(query(database, """
                SELECT c.relkind::text FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("p");
        assertThat(query(database, "SELECT logical_model, call_mode FROM obs.llm_usage")).containsExactly(logical, callMode);
        assertThat(query(database, """
                SELECT c.relrowsecurity::text, c.relforcerowsecurity::text
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """)).containsExactly("true", "true");
        assertThat(query(database, """
                SELECT pol.polname FROM pg_policy pol
                JOIN pg_class c ON c.oid = pol.polrelid
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage' AND pol.polname = 'tenant_isolation'
                """)).containsExactly("tenant_isolation");
        assertThat(query(database, "SELECT count(*) FROM obs.v_llm_real_model_call")).isNotEmpty();
    }

    private static String owner(DataSource database) throws Exception {
        return query(database, """
                SELECT pg_get_userbyid(c.relowner)
                FROM pg_class c
                JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'obs' AND c.relname = 'llm_usage'
                """).get(0);
    }

    private static void migrateBackend(DataSource database, boolean includeV205) throws Exception {
        execute(database, """
                DO $body$
                BEGIN
                    IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'obs_ops') THEN
                        CREATE ROLE obs_ops NOLOGIN NOBYPASSRLS;
                    END IF;
                END
                $body$
                """);
        Flyway.configure()
                .dataSource(database)
                .locations("filesystem:" + metricsDir(includeV205).toAbsolutePath())
                .table("flyway_schema_history")
                .defaultSchema("public")
                .load()
                .migrate();
    }

    private static synchronized Path metricsDir(boolean includeV205) throws Exception {
        Path repo = repoRoot();
        ensureMetricsRef(repo);
        Path dir = repo.resolve("llm-gateway/target/metrics-branch-" + (includeV205 ? "through-v205" : "through-v204"));
        Files.createDirectories(dir);
        List<String> names = new ArrayList<>(List.of("V202__task_state_events.sql", "V204__llm_observability.sql"));
        if (includeV205) {
            names.add("V205__price_band_and_calendar.sql");
        }
        for (String name : names) {
            Path out = dir.resolve(name);
            if (Files.exists(out) && Files.size(out) > 0) {
                continue;
            }
            Files.writeString(out, git(repo, "show", REF + ":" + MIGRATION_PREFIX + name));
        }
        return dir;
    }

    private static void ensureMetricsRef(Path repo) throws Exception {
        if (git(repo, "rev-parse", "--verify", "--quiet", REF).isBlank()) {
            git(repo, "fetch", "--depth=1", "origin", "feat/metrics-migrations-move");
        }
    }

    private static Path repoRoot() {
        Path dir = Path.of("").toAbsolutePath();
        for (Path current = dir; current != null; current = current.getParent()) {
            if (Files.isDirectory(current.resolve(".git"))) {
                return current;
            }
        }
        throw new IllegalStateException("找不到 git 仓库根目录，无法读取 #13 的迁移作为测试输入");
    }

    private static String git(Path repo, String... args) throws Exception {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.add("-C");
        command.add(repo.toString());
        command.addAll(List.of(args));
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes());
        int code = process.waitFor();
        if ("rev-parse".equals(args[0]) && code != 0) {
            return "";
        }
        if (code != 0) {
            throw new IllegalStateException("git " + String.join(" ", args) + " 失败: " + output);
        }
        return output;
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
                    rows.addAll(parts);
                }
            }
            return rows;
        }
    }
}
