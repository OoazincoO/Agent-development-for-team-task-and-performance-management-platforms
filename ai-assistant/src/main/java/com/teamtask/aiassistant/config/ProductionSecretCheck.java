package com.teamtask.aiassistant.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.Environment;

public class ProductionSecretCheck implements EnvironmentPostProcessor, Ordered {

    public static final String DEMO_DRAFT_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    public static final String DEMO_PASSWORD = "local-demo-only";
    public static final String DEMO_HMAC = "local-demo-only-auth-secret";
    public static final String DEMO_JOB_PASSWORD = "local-demo-only-job";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String mode = environment.getProperty("ai.business.mode", "mock");
        String exchange = environment.getProperty("ai.obo.token-exchange-url", "");
        if ("http".equalsIgnoreCase(mode) && (exchange == null || exchange.isBlank())) {
            throw new IllegalStateException("AI_BUSINESS_MODE=http 必须配置 AI_TOKEN_EXCHANGE_URL，拒绝启动");
        }
        if (Profiles.localOrTestOnly(environment)) {
            return;
        }
        requireJdbcAuditSink(environment);
        requireSecret(environment, "ai.draft-key", "AI_DRAFT_KEY", DEMO_DRAFT_KEY);
        requireSecret(environment, "spring.datasource.password", "数据库口令", DEMO_PASSWORD);
        requireSecret(environment, "spring.data.redis.password", "Redis 口令", DEMO_PASSWORD);
        requireSecret(environment, "spring.flyway.password", "Flyway 口令", DEMO_PASSWORD);
        requireSecret(environment, "spring.flyway.placeholders.aiRwPassword", "AI_DB_PASSWORD", DEMO_PASSWORD);
        requireSecret(environment, "spring.flyway.placeholders.aiJobPassword", "AI_JOB_DB_PASSWORD", DEMO_JOB_PASSWORD);
        requirePresent(environment, "ai.security.jwt.public-key-path", "JWT_PUBLIC_KEY_PATH");
        String hmac = environment.getProperty("ai.security.hmac-secret");
        if (hmac != null && !hmac.isBlank() && DEMO_HMAC.equals(hmac)) {
            throw new IllegalStateException("非 local/test 不能使用示例签名密钥");
        }
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }

    private static void requireJdbcAuditSink(Environment environment) {
        String sink = environment.getProperty("ai.audit.sink");
        if (sink != null && "jdbc".equals(sink.trim())) {
            return;
        }
        String shown = sink == null || sink.isBlank() ? "未配置" : sink.trim();
        throw new IllegalStateException("非 local/test 必须把 ai.audit.sink 设为 jdbc，当前为 " + shown + "，拒绝启动");
    }

    private static void requirePresent(Environment environment, String property, String label) {
        String value = environment.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(label + " 未配置，拒绝启动");
        }
    }

    private static void requireSecret(Environment environment, String property, String label, String demo) {
        String value = environment.getProperty(property);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(label + " 未配置，拒绝启动");
        }
        if (demo.equals(value)) {
            throw new IllegalStateException(label + " 不能使用示例值");
        }
    }
}
