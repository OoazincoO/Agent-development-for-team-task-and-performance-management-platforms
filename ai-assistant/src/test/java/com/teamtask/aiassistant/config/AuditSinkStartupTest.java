package com.teamtask.aiassistant.config;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.teamtask.aiassistant.AiAssistantApplication;
import com.teamtask.aiassistant.support.PostgresSupport;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.containers.PostgreSQLContainer;

class AuditSinkStartupTest {

    private static final String DRAFT_KEY = "QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVoxMjM0NTY=";
    private static final String PROD_PASSWORD = "audit-sink-jdbc-secret";
    private static final String RW_PASSWORD = "audit-sink-rw-secret";
    private static final String JOB_PASSWORD = "audit-sink-job-secret";

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer<?> PROD_DB = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("teamtask")
            .withUsername("teamtask")
            .withPassword(PROD_PASSWORD);

    private static Path publicKey;

    @BeforeAll
    static void keysAndDatabase() throws Exception {
        PROD_DB.start();
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        byte[] encoded = generator.generateKeyPair().getPublic().getEncoded();
        String pem = "-----BEGIN PUBLIC KEY-----\n"
                + Base64.getMimeEncoder(64, new byte[]{'\n'}).encodeToString(encoded)
                + "\n-----END PUBLIC KEY-----\n";
        publicKey = Files.createTempFile("jwt-public", ".pem");
        Files.writeString(publicKey, pem);
    }

    @Test
    void prodProfileRejectsUnsetAuditSink() {
        Exception ex = failProd();
        assertTrue(chain(ex).contains("ai.audit.sink"), chain(ex));
        assertTrue(chain(ex).contains("jdbc"), chain(ex));
    }

    @Test
    void prodProfileRejectsLogAuditSink() {
        Exception ex = failProd("--ai.audit.sink=log");
        assertTrue(chain(ex).contains("当前为 log"), chain(ex));
    }

    @Test
    void prodProfileRejectsBlankAuditSink() {
        Exception ex = failProd("--ai.audit.sink=");
        assertTrue(chain(ex).contains("未配置"), chain(ex));
        assertTrue(chain(ex).contains("ai.audit.sink"), chain(ex));
    }

    @Test
    void prodProfileRejectsMemoryAuditSink() {
        Exception ex = failProd("--ai.audit.sink=memory");
        assertTrue(chain(ex).contains("当前为 memory"), chain(ex));
    }

    @Test
    void prodAndLocalProfileRejectsLogAuditSink() {
        SpringApplication application = application("prod", "local");
        Exception ex = assertThrows(Exception.class, () -> application.run("--server.port=0", "--ai.audit.sink=log"));
        assertTrue(chain(ex).contains("当前为 log"), chain(ex));
        assertTrue(chain(ex).contains("jdbc"), chain(ex));
    }

    @Test
    void localProfileStartsWithLogAuditSink() {
        start(PostgresSupport.POSTGRES, "local", "log", "local-demo-only", "local-demo-only-job");
    }

    @Test
    void testProfileStartsWithLogAuditSink() {
        start(PostgresSupport.POSTGRES, "test", "log", "local-demo-only", "local-demo-only-job");
    }

    @Test
    void prodProfileStartsWithJdbcAuditSink() {
        start(PROD_DB, "prod", "jdbc", RW_PASSWORD, JOB_PASSWORD);
    }

    private static Exception failProd(String... extra) {
        SpringApplication application = application("prod");
        String[] args = new String[extra.length + 1];
        args[0] = "--server.port=0";
        System.arraycopy(extra, 0, args, 1, extra.length);
        return assertThrows(Exception.class, () -> application.run(args));
    }

    private static void start(PostgreSQLContainer<?> postgres, String profile, String sink,
                              String rwPassword, String jobPassword) {
        boolean prod = "prod".equals(profile);
        SpringApplication application = application(profile);
        try (ConfigurableApplicationContext context = application.run(
                "--server.port=0",
                "--spring.datasource.url=" + postgres.getJdbcUrl(),
                "--spring.datasource.username=ai_rw",
                "--spring.datasource.password=" + rwPassword,
                "--spring.data.redis.password=" + (prod ? "audit-sink-redis-secret" : "local-demo-only"),
                "--spring.flyway.user=" + postgres.getUsername(),
                "--spring.flyway.password=" + postgres.getPassword(),
                "--spring.flyway.placeholders.aiRwPassword=" + rwPassword,
                "--spring.flyway.placeholders.aiJobPassword=" + jobPassword,
                "--ai.audit.sink=" + sink,
                "--ai.job.enabled=false",
                "--ai.draft-key=" + DRAFT_KEY,
                "--ai.gateway.mode=" + (prod ? "http" : "mock"),
                "--ai.business.mode=" + (prod ? "http" : "mock"),
                "--ai.obo.token-exchange-url=https://auth.example/token",
                "--ai.security.jwt.public-key-path=" + publicKey)) {
            assertTrue(context.isActive());
        }
    }

    private static SpringApplication application(String... profiles) {
        SpringApplication application = new SpringApplication(AiAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setAdditionalProfiles(profiles);
        return application;
    }

    private static String chain(Throwable throwable) {
        StringBuilder text = new StringBuilder();
        while (throwable != null) {
            if (throwable.getMessage() != null) {
                text.append(throwable.getMessage()).append('\n');
            }
            throwable = throwable.getCause();
        }
        return text.toString();
    }
}
