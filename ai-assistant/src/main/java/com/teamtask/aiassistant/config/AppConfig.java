package com.teamtask.aiassistant.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import java.time.Clock;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
public class AppConfig {

    public static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    public static final String DEMO_DRAFT_KEY = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=";
    public static final String DEMO_HMAC = "local-demo-only-auth-secret";

    @Bean
    Clock clock() {
        return Clock.system(SHANGHAI);
    }

    @Bean(destroyMethod = "shutdown")
    ExecutorService aiExecutor() {
        return Executors.newVirtualThreadPerTaskExecutor();
    }

    @Bean
    Jackson2ObjectMapperBuilderCustomizer jsonNumbers() {
        return builder -> builder.featuresToEnable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
    }

    @Bean
    SecretKey draftKey(AiProperties properties, Environment environment) {
        boolean relaxed = Arrays.stream(environment.getActiveProfiles())
                .anyMatch(p -> p.equals("local") || p.equals("test"));
        if (!relaxed && "mock".equalsIgnoreCase(properties.getGateway().getMode())) {
            throw new IllegalStateException("AI_GATEWAY_MODE=mock 只能在 local 或 test 配置下使用");
        }
        if (!relaxed && "mock".equalsIgnoreCase(properties.getBusiness().getMode())) {
            throw new IllegalStateException("AI_BUSINESS_MODE=mock 只能在 local 或 test 配置下使用");
        }
        if (!relaxed && "hmac".equalsIgnoreCase(properties.getSecurity().getMode())) {
            throw new IllegalStateException("AI_AUTH_MODE=hmac 只能在 local 或 test 配置下使用");
        }
        if (!relaxed && DEMO_HMAC.equals(properties.getSecurity().getHmacSecret())) {
            throw new IllegalStateException("生产环境不能使用示例签名密钥");
        }
        if (!relaxed && DEMO_DRAFT_KEY.equals(properties.getDraftKey())) {
            throw new IllegalStateException("生产环境不能使用示例草稿密钥");
        }
        byte[] raw;
        try {
            raw = java.util.Base64.getDecoder().decode(properties.getDraftKey());
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("AI_DRAFT_KEY 必须是 Base64");
        }
        if (raw.length != 32) {
            throw new IllegalStateException("AI_DRAFT_KEY 解码后必须是 32 字节");
        }
        return new SecretKeySpec(raw, "AES");
    }
}
