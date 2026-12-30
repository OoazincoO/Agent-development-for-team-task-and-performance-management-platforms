package com.teamtask.app.config;

import com.teamtask.common.crypto.FieldCrypto;
import com.teamtask.common.id.SnowflakeIdGenerator;
import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;
import java.nio.file.Path;

@Configuration
@EnableConfigurationProperties(AppProperties.class)
public class InfrastructureConfig {

    private static final Logger log = LoggerFactory.getLogger(InfrastructureConfig.class);

    @Bean(name = "migratorDataSource")
    public DataSource migratorDataSource(AppProperties properties) {
        return pool("migrator", properties.getDatasource().getMigrator(), 2);
    }

    @Bean
    public Flyway flyway(@Qualifier("migratorDataSource") DataSource migrator, AppProperties properties) {
        new RoleProvisioner().ensure(
                migrator,
                properties.getDatasource().getApp().getUsername(),
                properties.getDatasource().getApp().getPassword());
        Flyway flyway = Flyway.configure()
                .dataSource(migrator)
                .locations("classpath:db/migration")
                .load();
        flyway.migrate();
        new ObsAccessProvisioner().grant(migrator);
        return flyway;
    }

    @Bean
    @Primary
    @DependsOn("flyway")
    public DataSource dataSource(AppProperties properties) {
        return pool("app", properties.getDatasource().getApp(), 10);
    }

    @Bean
    public FieldCrypto fieldCrypto(AppProperties properties) {
        AppProperties.Crypto crypto = properties.getCrypto();
        FieldCrypto value = FieldCrypto.load(crypto.getKeyBase64(), Path.of(crypto.getKeyPath()), crypto.isGenerateIfMissing());
        if (crypto.isGenerateIfMissing() && (crypto.getKeyBase64() == null || crypto.getKeyBase64().isBlank())) {
            log.info("data encryption key file: {}", Path.of(crypto.getKeyPath()).toAbsolutePath());
        }
        return value;
    }

    @Bean
    public SnowflakeIdGenerator snowflakeIdGenerator(AppProperties properties) {
        return new SnowflakeIdGenerator(properties.getSnowflake().getWorkerId());
    }

    private static DataSource pool(String name, AppProperties.Pool pool, int max) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setPoolName(name);
        dataSource.setJdbcUrl(pool.getUrl());
        dataSource.setUsername(pool.getUsername());
        dataSource.setPassword(pool.getPassword());
        dataSource.setMaximumPoolSize(max);
        dataSource.setMinimumIdle(0);
        dataSource.setInitializationFailTimeout(-1);
        return dataSource;
    }
}
