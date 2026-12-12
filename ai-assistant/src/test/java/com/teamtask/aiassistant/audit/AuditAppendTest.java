package com.teamtask.aiassistant.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.support.PostgresSupport;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;

@SpringBootTest
@ActiveProfiles("test")
class AuditAppendTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresSupport.apply(registry);
    }

    @BeforeAll
    static void stubAppendFunction() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                PostgresSupport.POSTGRES.getJdbcUrl(),
                PostgresSupport.POSTGRES.getUsername(),
                PostgresSupport.POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE SCHEMA IF NOT EXISTS audit;
                    CREATE TABLE IF NOT EXISTS audit.audit_log (
                        tenant_id bigint,
                        id bigint,
                        actor_user_id bigint,
                        agent_id text,
                        action text,
                        resource_type text,
                        resource_id text,
                        result text,
                        detail jsonb,
                        ip inet,
                        trace_id text,
                        request_id text,
                        confirmed_by bigint,
                        data_scope text,
                        user_agent text
                    );
                    CREATE OR REPLACE FUNCTION audit.append_audit_log(
                        p_tenant_id bigint,
                        p_id bigint,
                        p_action text,
                        p_result text,
                        p_actor_user_id bigint DEFAULT NULL,
                        p_agent_id text DEFAULT NULL,
                        p_resource_type text DEFAULT NULL,
                        p_resource_id text DEFAULT NULL,
                        p_detail jsonb DEFAULT '{}'::jsonb,
                        p_ip inet DEFAULT NULL,
                        p_trace_id text DEFAULT NULL,
                        p_request_id text DEFAULT NULL,
                        p_confirmed_by bigint DEFAULT NULL,
                        p_data_scope text DEFAULT NULL,
                        p_user_agent text DEFAULT NULL
                    ) RETURNS audit.audit_log
                    LANGUAGE plpgsql
                    SECURITY DEFINER
                    SET search_path = pg_catalog, audit
                    AS $body$
                    DECLARE
                        v_row audit.audit_log;
                    BEGIN
                        IF p_tenant_id IS DISTINCT FROM current_setting('app.tenant_id')::bigint THEN
                            RAISE EXCEPTION 'audit append tenant_id does not match app.tenant_id'
                                USING ERRCODE = '42501';
                        END IF;
                        IF p_request_id = 'force-fail' THEN
                            RAISE EXCEPTION 'forced audit failure' USING ERRCODE = '42501';
                        END IF;
                        INSERT INTO audit.audit_log (
                            tenant_id, id, actor_user_id, agent_id, action, resource_type, resource_id,
                            result, detail, ip, trace_id, request_id, confirmed_by, data_scope, user_agent
                        ) VALUES (
                            p_tenant_id, p_id, p_actor_user_id, p_agent_id, p_action, p_resource_type, p_resource_id,
                            p_result, COALESCE(p_detail, '{}'::jsonb), p_ip, p_trace_id, p_request_id,
                            p_confirmed_by, p_data_scope, p_user_agent
                        ) RETURNING * INTO v_row;
                        RETURN v_row;
                    END;
                    $body$;
                    REVOKE ALL ON SCHEMA audit FROM PUBLIC;
                    GRANT USAGE ON SCHEMA audit TO ai_rw;
                    REVOKE ALL ON TABLE audit.audit_log FROM PUBLIC, ai_rw;
                    REVOKE ALL ON FUNCTION audit.append_audit_log(
                        bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
                    ) FROM PUBLIC;
                    GRANT EXECUTE ON FUNCTION audit.append_audit_log(
                        bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
                    ) TO ai_rw;
                    """);
        }
    }

    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    PlatformTransactionManager transactions;
    @Autowired
    javax.sql.DataSource dataSource;

    @Test
    void appendUsesTheFunctionAndMismatchIsRejected() throws Exception {
        JdbcAuditSink sink = new JdbcAuditSink(jdbc, transactions);
        sink.append(event(1, "req-ok", "{}"));
        try (Connection admin = DriverManager.getConnection(
                PostgresSupport.POSTGRES.getJdbcUrl(),
                PostgresSupport.POSTGRES.getUsername(),
                PostgresSupport.POSTGRES.getPassword());
             var statement = admin.createStatement();
             var rows = statement.executeQuery("select request_id, confirmed_by, data_scope from audit.audit_log where request_id = 'req-ok'")) {
            assertTrue(rows.next());
            assertEquals("req-ok", rows.getString(1));
            assertEquals(42L, rows.getLong(2));
            assertEquals("SELF", rows.getString(3));
        }
        try (Connection rw = dataSource.getConnection()) {
            SQLException denied = assertThrows(SQLException.class, () -> rw.createStatement().executeQuery("select * from audit.audit_log"));
            assertEquals("42501", denied.getSQLState());
        }
        try (Connection rw = dataSource.getConnection()) {
            rw.setAutoCommit(false);
            try (var statement = rw.createStatement()) {
                statement.execute("select set_config('app.tenant_id', '1', true)");
                SQLException mismatch = assertThrows(SQLException.class, () -> statement.execute(
                        "select audit.append_audit_log(2, 1, 'ai.draft.confirm', 'OK', 42, 'ai-assistant', 'ai.draft', '1', '{}'::jsonb, null, 't', 'req-mismatch', 42, 'SELF', null)"));
                assertTrue(mismatch.getMessage().contains("tenant_id"));
            }
            rw.rollback();
        }
        try (Connection admin = DriverManager.getConnection(
                PostgresSupport.POSTGRES.getJdbcUrl(),
                PostgresSupport.POSTGRES.getUsername(),
                PostgresSupport.POSTGRES.getPassword());
             var rows = admin.createStatement().executeQuery("select count(*) from audit.audit_log where request_id = 'req-mismatch'")) {
            assertTrue(rows.next());
            assertEquals(0, rows.getInt(1));
        }
    }

    @Test
    void failedAuditIsLoggedWithRequestIdAndNotDropped() {
        Logger logger = (Logger) LoggerFactory.getLogger(JdbcAuditSink.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            JdbcAuditSink sink = new JdbcAuditSink(jdbc, transactions);
            AiException ex = assertThrows(AiException.class, () -> sink.append(event(1, "force-fail", "{\"secret\":\"mock-obo.should-not-log\"}")));
            assertEquals("AUDIT_FAILED", ex.code().name());
            assertFalse(ex.getMessage().contains("mock-obo"));
            assertTrue(appender.list.stream().anyMatch(item ->
                    item.getFormattedMessage().contains("request_id=force-fail")
                            && !item.getFormattedMessage().contains("mock-obo")));
        } finally {
            logger.detachAppender(appender);
        }
    }

    private static AuditEvent event(long tenantId, String requestId, String detail) {
        return new AuditEvent(tenantId, 9001, "ai.draft.confirm", "OK", 42, "1", "trace", requestId, 42L, "SELF", detail);
    }
}
