package com.teamtask.app;

import com.teamtask.app.web.GlobalExceptionHandler;
import com.teamtask.app.web.SecurityMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.UncategorizedSQLException;

import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

class MissingTenantMetricTest {

    @Test
    void countsMissingParameterAndInvalidTenantCast() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new SecurityMetrics(registry));
        handler.data(new UncategorizedSQLException("task", "sql", new SQLException("missing", "42704")));
        handler.data(new UncategorizedSQLException("task", "sql", new SQLException("bad cast", "22P02")));
        assertThat(registry.get("db.tenant.context.missing").counter().count()).isEqualTo(2.0);
    }
}
