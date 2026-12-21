package com.teamtask.aiassistant.config;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.teamtask.aiassistant.AiAssistantApplication;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;

class ProductionSecretCheckTest {

    @Test
    void prodProfileFailsStartupWhenSecretsAreMissing() {
        SpringApplication application = new SpringApplication(AiAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setAdditionalProfiles("prod");
        Exception ex = assertThrows(Exception.class, () -> application.run(
                "--server.port=0",
                "--ai.gateway.mode=http",
                "--ai.business.mode=http",
                "--ai.obo.token-exchange-url=https://auth.example/token",
                "--ai.audit.sink=jdbc"));
        assertTrue(chain(ex).contains("未配置"), chain(ex));
    }

    @Test
    void prodProfileRejectsDemoPassword() {
        SpringApplication application = new SpringApplication(AiAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setAdditionalProfiles("prod");
        Exception ex = assertThrows(Exception.class, () -> application.run(
                "--server.port=0",
                "--ai.draft-key=QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVoxMjM0NTY=",
                "--spring.datasource.password=local-demo-only",
                "--spring.flyway.password=not-the-demo",
                "--spring.flyway.placeholders.aiRwPassword=not-the-demo",
                "--spring.flyway.placeholders.aiJobPassword=not-the-demo",
                "--ai.security.jwt.public-key-path=/tmp/jwt-public.pem",
                "--ai.gateway.mode=http",
                "--ai.business.mode=http",
                "--ai.obo.token-exchange-url=https://auth.example/token",
                "--ai.audit.sink=jdbc"));
        assertTrue(chain(ex).contains("示例"), chain(ex));
    }

    @Test
    void prodProfileRejectsMissingRedisPassword() {
        Exception ex = assertThrows(Exception.class, () -> prod("--spring.data.redis.password="));
        assertTrue(chain(ex).contains("Redis 口令"), chain(ex));
        assertTrue(chain(ex).contains("未配置"), chain(ex));
    }

    @Test
    void prodProfileRejectsDemoRedisPassword() {
        Exception ex = assertThrows(Exception.class, () -> prod("--spring.data.redis.password=local-demo-only"));
        assertTrue(chain(ex).contains("Redis 口令"), chain(ex));
        assertTrue(chain(ex).contains("示例"), chain(ex));
    }

    @Test
    void prodProfileAcceptsNonDemoRedisPassword() {
        Exception ex = assertThrows(Exception.class, () -> prod("--spring.data.redis.password=not-the-demo-redis"));
        assertFalse(chain(ex).contains("Redis 口令"), chain(ex));
    }

    @Test
    void httpModeWithoutTokenExchangeFailsClosed() {
        SpringApplication application = new SpringApplication(AiAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setAdditionalProfiles("test");
        Exception ex = assertThrows(Exception.class, () -> application.run(
                "--server.port=0",
                "--ai.business.mode=http"));
        assertTrue(chain(ex).contains("AI_TOKEN_EXCHANGE_URL"), chain(ex));
    }

    @Test
    void imageDoesNotDefaultToLocalAndMigrationDoesNotCreateObsTables() throws Exception {
        String dockerfile = Files.readString(Path.of("Dockerfile"));
        assertFalse(dockerfile.contains("SPRING_PROFILES_ACTIVE"));
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V1__ai_draft_and_trace.sql"));
        assertFalse(sql.contains("CREATE TABLE obs."));
        assertTrue(sql.contains("CREATE TABLE ai.draft"));
        assertTrue(sql.contains("REVOKE ALL ON FUNCTION ai.expire_due_drafts() FROM PUBLIC"));
        assertTrue(sql.contains("REVOKE ALL ON FUNCTION ai.expire_due_drafts() FROM ai_rw"));
        assertTrue(sql.contains("GRANT EXECUTE ON FUNCTION ai.expire_due_drafts() TO ai_job"));
        assertTrue(sql.contains("NOBYPASSRLS"));
        String testSql = Files.readString(Path.of("src/test/resources/db/migration/V900__obs_tables_for_tests.sql"));
        assertTrue(testSql.contains("CREATE TABLE obs.ai_trace"));
        assertFalse(testSql.contains("guardrail_suspect"));
    }

    private static void prod(String redisArgument) {
        SpringApplication application = new SpringApplication(AiAssistantApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        application.setAdditionalProfiles("prod");
        application.run(
                "--server.port=0",
                "--ai.draft-key=QUJDREVGR0hJSktMTU5PUFFSU1RVVldYWVoxMjM0NTY=",
                "--spring.datasource.password=not-the-demo",
                "--spring.flyway.password=not-the-demo",
                "--spring.flyway.placeholders.aiRwPassword=not-the-demo",
                "--spring.flyway.placeholders.aiJobPassword=not-the-demo",
                "--ai.security.jwt.public-key-path=/tmp/jwt-public.pem",
                "--ai.gateway.mode=http",
                "--ai.business.mode=http",
                "--ai.obo.token-exchange-url=https://auth.example/token",
                "--ai.audit.sink=jdbc",
                redisArgument);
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
