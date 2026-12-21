package com.teamtask.aiassistant.support;

import java.util.Map;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.testcontainers.containers.GenericContainer;

/**
 * 测试里的 Spring 上下文连到同一个无口令 Redis，避免每个用例各自起容器。
 * 如果测试已经把 spring.data.redis.host 指到别处，则不覆盖。
 */
public class RedisTestEnvironment implements EnvironmentPostProcessor, Ordered {

    @SuppressWarnings("resource")
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine")
            .withExposedPorts(6379);

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        String profiles = String.join(",", environment.getActiveProfiles()) + ","
                + environment.getProperty("spring.profiles.active", "");
        if (!profiles.contains("test") && !profiles.contains("local")) {
            return;
        }
        String host = environment.getProperty("spring.data.redis.host", "localhost");
        if (!"localhost".equals(host)) {
            return;
        }
        synchronized (REDIS) {
            if (!REDIS.isRunning()) {
                REDIS.start();
            }
        }
        environment.getPropertySources().addFirst(new MapPropertySource("redis-test", Map.of(
                "spring.data.redis.host", REDIS.getHost(),
                "spring.data.redis.port", Integer.toString(REDIS.getMappedPort(6379)),
                "spring.data.redis.password", ""
        )));
    }

    @Override
    public int getOrder() {
        return Ordered.LOWEST_PRECEDENCE;
    }
}
