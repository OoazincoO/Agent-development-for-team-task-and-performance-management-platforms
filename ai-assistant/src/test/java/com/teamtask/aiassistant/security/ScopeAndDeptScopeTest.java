package com.teamtask.aiassistant.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.tool.Tooling.ScopeGuard;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "ai.audit.sink=jdbc")
@ActiveProfiles("test")
class ScopeAndDeptScopeTest {

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("teamtask")
            .withUsername("teamtask")
            .withPassword("local-demo-only");

    static {
        POSTGRES.start();
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "ai_rw");
        registry.add("spring.datasource.password", () -> "local-demo-only");
        registry.add("spring.flyway.user", POSTGRES::getUsername);
        registry.add("spring.flyway.password", POSTGRES::getPassword);
        registry.add("spring.flyway.placeholders.aiRwPassword", () -> "local-demo-only");
        registry.add("spring.flyway.placeholders.aiJobPassword", () -> "local-demo-only-job");
    }

    @BeforeAll
    static void bizTablesAndAuditStub() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    DO $$ BEGIN
                      IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'ai_rw') THEN
                        CREATE ROLE ai_rw LOGIN PASSWORD 'local-demo-only' NOBYPASSRLS;
                      END IF;
                    END $$;
                    CREATE SCHEMA IF NOT EXISTS biz;
                    CREATE TABLE IF NOT EXISTS biz.org_dept (
                        tenant_id BIGINT NOT NULL,
                        id BIGINT NOT NULL,
                        deleted BOOLEAN NOT NULL DEFAULT false,
                        PRIMARY KEY (tenant_id, id)
                    );
                    CREATE TABLE IF NOT EXISTS biz.org_dept_closure (
                        tenant_id BIGINT NOT NULL,
                        ancestor_id BIGINT NOT NULL,
                        descendant_id BIGINT NOT NULL,
                        depth INT NOT NULL,
                        PRIMARY KEY (tenant_id, ancestor_id, descendant_id)
                    );
                    CREATE TABLE IF NOT EXISTS biz.sys_user (
                        tenant_id BIGINT NOT NULL,
                        id BIGINT NOT NULL,
                        dept_id BIGINT NOT NULL,
                        status SMALLINT NOT NULL,
                        scope_ver INT NOT NULL,
                        password_hash TEXT NOT NULL,
                        totp_secret_enc BYTEA,
                        PRIMARY KEY (tenant_id, id)
                    );
                    ALTER TABLE biz.org_dept ENABLE ROW LEVEL SECURITY;
                    ALTER TABLE biz.org_dept FORCE ROW LEVEL SECURITY;
                    ALTER TABLE biz.org_dept_closure ENABLE ROW LEVEL SECURITY;
                    ALTER TABLE biz.org_dept_closure FORCE ROW LEVEL SECURITY;
                    ALTER TABLE biz.sys_user ENABLE ROW LEVEL SECURITY;
                    ALTER TABLE biz.sys_user FORCE ROW LEVEL SECURITY;
                    DROP POLICY IF EXISTS tenant_isolation ON biz.org_dept;
                    DROP POLICY IF EXISTS tenant_isolation ON biz.org_dept_closure;
                    DROP POLICY IF EXISTS tenant_isolation ON biz.sys_user;
                    CREATE POLICY tenant_isolation ON biz.org_dept
                        USING (tenant_id = current_setting('app.tenant_id')::bigint);
                    CREATE POLICY tenant_isolation ON biz.org_dept_closure
                        USING (tenant_id = current_setting('app.tenant_id')::bigint);
                    CREATE POLICY tenant_isolation ON biz.sys_user
                        USING (tenant_id = current_setting('app.tenant_id')::bigint);
                    GRANT USAGE ON SCHEMA biz TO ai_rw;
                    GRANT SELECT (tenant_id, id, status, scope_ver, dept_id) ON biz.sys_user TO ai_rw;
                    GRANT SELECT (tenant_id, ancestor_id, descendant_id, depth) ON biz.org_dept_closure TO ai_rw;
                    GRANT SELECT (tenant_id, id, deleted) ON biz.org_dept TO ai_rw;

                    INSERT INTO biz.org_dept (tenant_id, id) VALUES (1, 1), (1, 2), (1, 3), (1, 4);
                    INSERT INTO biz.org_dept_closure (tenant_id, ancestor_id, descendant_id, depth) VALUES
                        (1, 1, 1, 0), (1, 1, 2, 1), (1, 1, 3, 2), (1, 1, 4, 1),
                        (1, 2, 2, 0), (1, 2, 3, 1),
                        (1, 3, 3, 0),
                        (1, 4, 4, 0);
                    INSERT INTO biz.sys_user (tenant_id, id, dept_id, status, scope_ver, password_hash, totp_secret_enc) VALUES
                        (1, 42, 2, 1, 1, 'hash-42', decode('00', 'hex')),
                        (1, 7, 2, 1, 3, 'hash-7', NULL),
                        (1, 30, 3, 1, 1, 'hash-30', NULL),
                        (1, 40, 4, 1, 1, 'hash-40', NULL),
                        (1, 10, 1, 1, 1, 'hash-10', NULL);

                    CREATE SCHEMA IF NOT EXISTS audit;
                    CREATE TABLE IF NOT EXISTS audit.audit_log (
                        tenant_id bigint, id bigint, actor_user_id bigint, agent_id text, action text,
                        resource_type text, resource_id text, result text, detail jsonb, ip inet,
                        trace_id text, request_id text, confirmed_by bigint, data_scope text, user_agent text
                    );
                    CREATE OR REPLACE FUNCTION audit.append_audit_log(
                        p_tenant_id bigint, p_id bigint, p_action text, p_result text,
                        p_actor_user_id bigint DEFAULT NULL, p_agent_id text DEFAULT NULL,
                        p_resource_type text DEFAULT NULL, p_resource_id text DEFAULT NULL,
                        p_detail jsonb DEFAULT '{}'::jsonb, p_ip inet DEFAULT NULL,
                        p_trace_id text DEFAULT NULL, p_request_id text DEFAULT NULL,
                        p_confirmed_by bigint DEFAULT NULL, p_data_scope text DEFAULT NULL,
                        p_user_agent text DEFAULT NULL
                    ) RETURNS audit.audit_log
                    LANGUAGE plpgsql SECURITY DEFINER SET search_path = pg_catalog, audit
                    AS $body$
                    DECLARE v_row audit.audit_log;
                    BEGIN
                        IF p_tenant_id IS DISTINCT FROM current_setting('app.tenant_id')::bigint THEN
                            RAISE EXCEPTION 'audit append tenant_id does not match app.tenant_id' USING ERRCODE = '42501';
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
                    GRANT USAGE ON SCHEMA audit TO ai_rw;
                    REVOKE ALL ON TABLE audit.audit_log FROM ai_rw;
                    GRANT EXECUTE ON FUNCTION audit.append_audit_log(
                        bigint, bigint, text, text, bigint, text, text, text, jsonb, inet, text, text, bigint, text, text
                    ) TO ai_rw;
                    """);
        }
    }

    @LocalServerPort
    int port;
    @Autowired
    HmacTokens tokens;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    ScopeVersionGuard scopeVersions;
    @Autowired
    ScopeGuard scopeGuard;

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    void matchingScopeVerPasses() throws Exception {
        HttpResponse<String> response = get("/api/ai/v1/capabilities", bearer(7, 2, "DEPT_LEADER", 3), "match-scope");
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("X-Trace-Id").isPresent());
    }

    @Test
    void staleScopeVerIsRejectedAndAudited() throws Exception {
        HttpResponse<String> response = get("/api/ai/v1/capabilities", bearer(7, 2, "DEPT_LEADER", 9), "stale-scope");
        assertEquals(401, response.statusCode(), response.body());
        JsonNode body = mapper.readTree(response.body());
        assertEquals("UNAUTHORIZED", body.get("code").asText());
        assertEquals("登录已失效", body.get("message").asText());
        assertTrue(body.hasNonNull("traceId"));
        try (Connection admin = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var rows = admin.createStatement().executeQuery(
                     "select result, detail->>'reason' from audit.audit_log where request_id = 'stale-scope'")) {
            assertTrue(rows.next());
            assertEquals("DENIED", rows.getString(1));
            assertEquals("STALE_SCOPE", rows.getString(2));
        }
    }

    @Test
    void departmentLeaderSeesSubdepartmentButNotSiblingOrParent() {
        UserPrincipal leader = scopeVersions.enforce(principal(7, 2, "DEPT_LEADER", "DEPT_AND_SUB", 3), "leader", true);
        assertTrue(leader.deptVisible(2L));
        assertTrue(leader.deptVisible(3L));
        assertFalse(leader.deptVisible(4L));
        assertFalse(leader.deptVisible(1L));
        scopeGuard.check(leader, 3L, 30L);
        assertThrows(AiException.class, () -> scopeGuard.check(leader, 4L, null));
        assertThrows(AiException.class, () -> scopeGuard.check(leader, 1L, null));
        assertThrows(AiException.class, () -> scopeGuard.check(leader, null, 40L));
        assertThrows(AiException.class, () -> scopeGuard.check(leader, null, 10L));
    }

    @Test
    void aiRwCannotReadPasswordHashButCanReadGrantedColumns() throws Exception {
        try (Connection rw = DriverManager.getConnection(POSTGRES.getJdbcUrl(), "ai_rw", "local-demo-only")) {
            rw.setAutoCommit(false);
            try (Statement statement = rw.createStatement()) {
                statement.execute("SELECT set_config('app.tenant_id', '1', true)");
                assertDenied(statement, "SELECT password_hash FROM biz.sys_user");
                assertDenied(statement, "SELECT totp_secret_enc FROM biz.sys_user");
                try (var rows = statement.executeQuery(
                        "SELECT tenant_id, id, status, scope_ver, dept_id FROM biz.sys_user WHERE id = 42")) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt("status"));
                    assertEquals(1, rows.getInt("scope_ver"));
                    assertEquals(2L, rows.getLong("dept_id"));
                }
            }
            rw.rollback();
        }
    }

    @Test
    void employeeStillSeesOnlySelf() {
        UserPrincipal employee = scopeVersions.enforce(principal(42, 2, "EMPLOYEE", "SELF", 1), "employee", true);
        scopeGuard.check(employee, 2L, 42L);
        assertFalse(employee.deptVisible(3L));
        assertThrows(AiException.class, () -> scopeGuard.check(employee, null, 30L));
        assertThrows(AiException.class, () -> scopeGuard.check(employee, 3L, null));
    }

    private static void assertDenied(Statement statement, String sql) throws Exception {
        statement.execute("SAVEPOINT secret_probe");
        SQLException denied = assertThrows(SQLException.class, () -> statement.executeQuery(sql));
        assertEquals("42501", denied.getSQLState());
        statement.execute("ROLLBACK TO SAVEPOINT secret_probe");
    }

    private HttpResponse<String> get(String path, String auth, String requestId) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", auth)
                .header("X-Request-Id", requestId)
                .GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String bearer(long user, long dept, String role, int scopeVer) {
        String scope = "DEPT_LEADER".equals(role) ? "DEPT_AND_SUB" : "SELF";
        return "Bearer " + tokens.issue(principal(user, dept, role, scope, scopeVer),
                "local-demo-only-auth-secret", Instant.now().plusSeconds(600));
    }

    private static UserPrincipal principal(long user, long dept, String role, String scope, int scopeVer) {
        return new UserPrincipal(user, 1, dept, role, scopeVer, "张三", scope, Set.of(dept));
    }
}
