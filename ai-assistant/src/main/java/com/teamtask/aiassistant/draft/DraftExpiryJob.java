package com.teamtask.aiassistant.draft;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@ConditionalOnProperty(name = "ai.job.enabled", havingValue = "true")
public class DraftExpiryJob {

    @Bean(destroyMethod = "close")
    DataSource aiJobDataSource(Environment environment) {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(environment.getProperty("spring.datasource.url"));
        config.setUsername("ai_scheduler");
        config.setPassword(environment.getProperty("ai.job.password"));
        config.setMaximumPoolSize(1);
        config.setPoolName("ai-job");
        return new HikariDataSource(config);
    }

    @Bean
    Runner aiJobRunner(DataSource aiJobDataSource) {
        return new Runner(aiJobDataSource);
    }

    static final class Runner {
        private final DataSource dataSource;

        Runner(DataSource dataSource) {
            this.dataSource = dataSource;
        }

        @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
        public void expire() {
            try (var connection = dataSource.getConnection();
                 var statement = connection.createStatement()) {
                statement.execute("SET ROLE ai_job");
                statement.execute("SELECT ai.expire_due_drafts()");
            } catch (Exception ex) {
                throw new IllegalStateException("草稿过期任务失败", ex);
            }
        }
    }
}
