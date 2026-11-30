package com.teamtask.aiassistant.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.testcontainers.containers.PostgreSQLContainer;

public final class PostgresSupport {

    @SuppressWarnings("resource")
    public static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("teamtask")
            .withUsername("teamtask")
            .withPassword("local-demo-only")
            .withInitScript("sql/init-role.sql");

    static {
        POSTGRES.start();
    }

    private PostgresSupport() {
    }

    public static void apply(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "ai_rw");
        registry.add("spring.datasource.password", () -> "local-demo-only");
        registry.add("spring.flyway.user", POSTGRES::getUsername);
        registry.add("spring.flyway.password", POSTGRES::getPassword);
        registry.add("AI_DB_PASSWORD", () -> "local-demo-only");
    }
}
