package com.teamtask.llmgw.config;

import com.teamtask.llmgw.credential.CredentialVerifier;
import com.teamtask.llmgw.credential.StubCredentialVerifier;
import com.teamtask.llmgw.provider.DeepSeekCredentialVerifier;
import com.teamtask.llmgw.provider.DeepSeekTransport;
import com.teamtask.llmgw.provider.JdkDeepSeekTransport;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;

import javax.sql.DataSource;
import java.time.Clock;
import java.util.Set;

@Configuration
public class GatewayInfrastructure {

    private static final Logger log = LoggerFactory.getLogger(GatewayInfrastructure.class);

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    DeepSeekTransport deepSeekTransport(GatewayProperties properties) {
        return new JdkDeepSeekTransport(properties);
    }

    @Bean
    CredentialVerifier credentialVerifier(GatewayProperties properties, DeepSeekTransport transport) {
        if (properties.liveUpstream()) {
            return new DeepSeekCredentialVerifier(transport);
        }
        return new StubCredentialVerifier();
    }

    @Bean
    String authModeGuard(Environment environment, GatewayProperties properties) {
        AuthModeGuard.verify(environment.getActiveProfiles(), properties.getAuthMode());
        return "auth-mode-checked";
    }

    @Bean
    ApplicationRunner startupChecks(GatewayProperties properties) {
        return args -> {
            if (!Set.of("mock", "deepseek").contains(properties.getUpstream().toLowerCase())) {
                throw new IllegalStateException("LLM_GATEWAY_UPSTREAM 只能是 mock 或 deepseek");
            }
            if (!Set.of("LIVE", "RECORD", "REPLAY_STRICT", "REPLAY_FIRST").contains(properties.getCallMode())) {
                throw new IllegalStateException("LLM_GATEWAY_CALL_MODE 无效");
            }
            if (!properties.liveUpstream()) {
                log.warn("upstream=mock：返回模拟补全。录入凭证并把 LLM_GATEWAY_UPSTREAM 改为 deepseek 后才会真实调用");
            }
        };
    }
}

@Configuration
@Profile("!postgres")
class MemoryPersistenceConfig {

    @Bean
    com.teamtask.llmgw.config.MemoryConfigVersionStore configVersionStore() {
        return new MemoryConfigVersionStore();
    }

    @Bean
    com.teamtask.llmgw.credential.InMemoryModelCredentialRepository modelCredentialRepository() {
        return new com.teamtask.llmgw.credential.InMemoryModelCredentialRepository();
    }

    @Bean
    com.teamtask.llmgw.usage.InMemoryLlmUsageStore llmUsageStore() {
        return new com.teamtask.llmgw.usage.InMemoryLlmUsageStore();
    }
}

@Configuration
@Profile("postgres")
class PostgresPersistenceConfig {

    @Bean
    DataSource dataSource(org.springframework.core.env.Environment env) {
        com.zaxxer.hikari.HikariDataSource dataSource = new com.zaxxer.hikari.HikariDataSource();
        dataSource.setJdbcUrl(env.getRequiredProperty("spring.datasource.url"));
        dataSource.setUsername(env.getRequiredProperty("spring.datasource.username"));
        dataSource.setPassword(env.getRequiredProperty("spring.datasource.password"));
        dataSource.setMaximumPoolSize(5);
        return dataSource;
    }

    @Bean
    org.flywaydb.core.Flyway flyway(DataSource dataSource, org.springframework.core.env.Environment env) {
        org.flywaydb.core.Flyway flyway = GatewayFlyway.create(
                dataSource,
                env.getProperty("spring.flyway.default-schema", GatewayFlyway.SCHEMA),
                env.getProperty("spring.flyway.table", GatewayFlyway.TABLE));
        LlmUsagePartitionHandoff.migrate(dataSource, flyway);
        return flyway;
    }

    @Bean
    @org.springframework.context.annotation.DependsOn("flyway")
    org.springframework.jdbc.core.JdbcTemplate jdbcTemplate(DataSource dataSource) {
        return new org.springframework.jdbc.core.JdbcTemplate(dataSource);
    }

    @Bean
    org.springframework.transaction.PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new org.springframework.jdbc.datasource.DataSourceTransactionManager(dataSource);
    }

    @Bean
    @org.springframework.context.annotation.DependsOn("flyway")
    com.teamtask.llmgw.config.JdbcConfigVersionStore configVersionStore(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return new JdbcConfigVersionStore(jdbc);
    }

    @Bean
    @org.springframework.context.annotation.DependsOn("flyway")
    com.teamtask.llmgw.credential.JdbcModelCredentialRepository modelCredentialRepository(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return new com.teamtask.llmgw.credential.JdbcModelCredentialRepository(jdbc);
    }

    @Bean
    @org.springframework.context.annotation.DependsOn("flyway")
    com.teamtask.llmgw.usage.JdbcLlmUsageStore llmUsageStore(org.springframework.jdbc.core.JdbcTemplate jdbc) {
        return new com.teamtask.llmgw.usage.JdbcLlmUsageStore(jdbc);
    }
}