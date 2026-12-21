package com.teamtask.app;

import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
public abstract class AbstractIntegrationTest {

    @SuppressWarnings("resource")
    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>(
            DockerImageName.parse("pgvector/pgvector:pg16").asCompatibleSubstituteFor("postgres"))
            .withDatabaseName("teamtask")
            .withUsername("teamtask")
            .withPassword("local-demo-only");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379)
            .withCommand("redis-server", "--requirepass", "local-demo-only");

    @SuppressWarnings("resource")
    protected static final GenericContainer<?> RABBIT = new GenericContainer<>(DockerImageName.parse("rabbitmq:3-management"))
            .withExposedPorts(5672)
            .withEnv("RABBITMQ_DEFAULT_USER", "teamtask")
            .withEnv("RABBITMQ_DEFAULT_PASS", "local-demo-only")
            .waitingFor(Wait.forListeningPort());

    static {
        POSTGRES.start();
        REDIS.start();
        RABBIT.start();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("app.datasource.migrator.url", POSTGRES::getJdbcUrl);
        registry.add("app.datasource.migrator.username", POSTGRES::getUsername);
        registry.add("app.datasource.migrator.password", POSTGRES::getPassword);
        registry.add("app.datasource.app.url", POSTGRES::getJdbcUrl);
        registry.add("app.datasource.app.username", () -> "app_login");
        registry.add("app.datasource.app.password", () -> "local-demo-only");
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        registry.add("spring.data.redis.password", () -> "local-demo-only");
        registry.add("spring.rabbitmq.host", RABBIT::getHost);
        registry.add("spring.rabbitmq.port", () -> RABBIT.getMappedPort(5672));
        registry.add("spring.rabbitmq.username", () -> "teamtask");
        registry.add("spring.rabbitmq.password", () -> "local-demo-only");
    }
}
