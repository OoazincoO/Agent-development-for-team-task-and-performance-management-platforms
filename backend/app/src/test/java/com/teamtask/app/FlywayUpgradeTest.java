package com.teamtask.app;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class FlywayUpgradeTest {

    @Test
    void upgradesDatabaseAlreadyAtV206() throws Exception {
        upgrade(false);
    }

    @Test
    void upgradesDatabaseAlreadyAtV206AndV207() throws Exception {
        upgrade(true);
    }

    private static void upgrade(boolean applyV207) throws Exception {
        try (PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>(
                DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("upgrade")
                .withUsername("teamtask")
                .withPassword("local-demo-only")) {
            postgres.start();
            provisionRoles(postgres);
            Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration")
                    .target("206")
                    .load()
                    .migrate();
            if (applyV207) {
                try (Connection connection = DriverManager.getConnection(
                        postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                     Statement statement = connection.createStatement()) {
                    String v207 = new String(
                            FlywayUpgradeTest.class.getResourceAsStream("/upgrade/V207__gateway_role_and_ai_rw_obs_grants.sql")
                                    .readAllBytes(),
                            StandardCharsets.UTF_8);
                    statement.execute(v207);
                    statement.execute(
                            """
                            INSERT INTO flyway_schema_history (
                                installed_rank, version, description, type, script, checksum, installed_by, execution_time, success
                            ) VALUES (
                                (SELECT COALESCE(MAX(installed_rank), 0) + 1 FROM flyway_schema_history),
                                '207', 'gateway role and ai rw obs grants', 'SQL',
                                'V207__gateway_role_and_ai_rw_obs_grants.sql', 0, 'upgrade-test', 1, true
                            )
                            """);
                }
            }
            var configure = Flyway.configure()
                    .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                    .locations("classpath:db/migration");
            if (applyV207) {
                // 本分支不含 PR #16 的 V207 文件。库里已有该版本时，忽略“本地缺失”才能继续执行 V208。
                configure.ignoreMigrationPatterns("*:missing");
            }
            configure.load().migrate();
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery(
                         "SELECT version FROM flyway_schema_history WHERE success AND version = '208'")) {
                assertThat(rs.next()).isTrue();
            }
            try (Connection connection = DriverManager.getConnection(
                    postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
                 Statement statement = connection.createStatement();
                 ResultSet rs = statement.executeQuery("SELECT to_regclass('biz.task') IS NOT NULL")) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getBoolean(1)).isTrue();
            }
        }
    }

    private static void provisionRoles(PostgreSQLContainer<?> postgres) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE ROLE app_owner NOLOGIN NOBYPASSRLS NOINHERIT");
            statement.execute("CREATE ROLE auth_definer NOLOGIN BYPASSRLS NOINHERIT");
            statement.execute("CREATE ROLE app_rw NOLOGIN NOSUPERUSER NOBYPASSRLS NOINHERIT");
        }
    }
}
