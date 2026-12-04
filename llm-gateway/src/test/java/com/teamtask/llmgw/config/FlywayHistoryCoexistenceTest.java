package com.teamtask.llmgw.config;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.containers.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayHistoryCoexistenceTest {

    @Test
    void gatewayHistoryCoexistsWithBackendFlywaySchemaHistory() throws Exception {
        try (Database database = Database.open()) {
            Flyway backend = Flyway.configure()
                    .dataSource(database.dataSource)
                    .locations("classpath:db/backend-migration")
                    .schemas("public")
                    .defaultSchema("public")
                    .table("flyway_schema_history")
                    .load();
            backend.migrate();

            Flyway gateway = GatewayFlyway.create(database.dataSource);
            gateway.migrate();
            gateway.migrate();
            backend.migrate();

            assertThat(version(database, "public.flyway_schema_history")).isEqualTo("1");
            assertThat(script(database, "public.flyway_schema_history")).contains("backend_marker");
            assertThat(version(database, "llmgw.flyway_history_llmgw")).isEqualTo("1");
            assertThat(script(database, "llmgw.flyway_history_llmgw")).contains("llmgw_credential_and_usage");
            assertThat(migrationCount(database, "public.flyway_schema_history")).isEqualTo(1);
            assertThat(migrationCount(database, "llmgw.flyway_history_llmgw")).isEqualTo(1);
            assertThat(regclass(database, "public.flyway_history_llmgw")).isNull();
            assertThat(regclass(database, "llmgw.flyway_schema_history")).isNull();
            assertThat(count(database, "public.backend_marker")).isEqualTo(1);
            assertThat(regclass(database, "llmgw.model_credential")).isNotNull();
        }
    }

    @Test
    void rejectsTheSharedDefaultHistoryTableName() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:1/none", "x", "y");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> GatewayFlyway.create(dataSource, "public", "flyway_schema_history"))
                .isInstanceOf(IllegalStateException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> GatewayFlyway.create(dataSource, "public", GatewayFlyway.TABLE))
                .isInstanceOf(IllegalStateException.class);
    }

    private static String version(Database database, String table) throws Exception {
        return queryString(database, "SELECT version FROM " + table + " WHERE version IS NOT NULL ORDER BY installed_rank");
    }

    private static String script(Database database, String table) throws Exception {
        return queryString(database, "SELECT script FROM " + table + " WHERE version IS NOT NULL ORDER BY installed_rank");
    }

    private static int migrationCount(Database database, String table) throws Exception {
        return Integer.parseInt(queryString(database, "SELECT COUNT(*) FROM " + table + " WHERE version IS NOT NULL"));
    }

    private static int count(Database database, String table) throws Exception {
        return Integer.parseInt(queryString(database, "SELECT COUNT(*) FROM " + table));
    }

    private static String regclass(Database database, String name) throws Exception {
        return queryString(database, "SELECT to_regclass('" + name + "')::text");
    }

    private static String queryString(Database database, String sql) throws Exception {
        try (Connection connection = database.dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            result.next();
            return result.getString(1);
        }
    }

    private static final class Database implements AutoCloseable {
        private final DataSource dataSource;
        private final PostgreSQLContainer<?> container;

        private Database(DataSource dataSource, PostgreSQLContainer<?> container) {
            this.dataSource = dataSource;
            this.container = container;
        }

        static Database open() throws Exception {
            if (dockerAvailable()) {
                PostgreSQLContainer<?> container = new PostgreSQLContainer<>("postgres:16-alpine")
                        .withDatabaseName("teamtask")
                        .withUsername("teamtask")
                        .withPassword("local-demo-only");
                container.start();
                return new Database(new DriverManagerDataSource(
                        container.getJdbcUrl(), container.getUsername(), container.getPassword()), container);
            }
            createLocalDatabase();
            return new Database(new DriverManagerDataSource(
                    "jdbc:postgresql://localhost:5432/llmgw_flyway_it", "teamtask", "local-demo-only"), null);
        }

        @Override
        public void close() {
            if (container != null) {
                container.close();
            }
        }
    }

    private static boolean dockerAvailable() {
        boolean socket = new java.io.File("/var/run/docker.sock").exists();
        if (!socket && System.getenv("DOCKER_HOST") == null) {
            return false;
        }
        try {
            return DockerClientFactory.instance().isDockerAvailable();
        } catch (Throwable ex) {
            return false;
        }
    }

    private static void createLocalDatabase() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                "jdbc:postgresql://localhost:5432/postgres", "teamtask", "local-demo-only");
             Statement statement = connection.createStatement()) {
            statement.execute("DROP DATABASE IF EXISTS llmgw_flyway_it WITH (FORCE)");
            statement.execute("CREATE DATABASE llmgw_flyway_it");
        }
    }
}
