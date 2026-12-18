package com.teamtask.aiassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.aiassistant.business.MockBusiness;
import com.teamtask.aiassistant.gateway.MockLlmGatewayClient;
import com.teamtask.aiassistant.security.HmacTokens;
import com.teamtask.aiassistant.audit.RecordingAuditSink;
import com.teamtask.aiassistant.security.MockTokenExchange;
import com.teamtask.aiassistant.security.UserPrincipal;
import com.teamtask.aiassistant.support.PostgresSupport;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class AssistantFlowTest {

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        PostgresSupport.apply(registry);
    }

    @LocalServerPort
    int port;

    @Autowired
    HmacTokens tokens;
    @Autowired
    ObjectMapper mapper;
    @Autowired
    javax.sql.DataSource dataSource;
    @Autowired
    MockLlmGatewayClient gateway;
    @Autowired
    MockTokenExchange exchange;
    @Autowired
    MockBusiness.MockWrite writes;
    @Autowired
    RecordingAuditSink audits;

    private final HttpClient http = HttpClient.newHttpClient();
    private String employee;

    @BeforeEach
    void token() {
        employee = bearer(42, 1, 7, "EMPLOYEE");
    }

    @Test
    void llmUsageAcceptsBusinessRuleAndMockCallMode() throws Exception {
        execTenant(1, """
                insert into obs.llm_usage (
                    gateway_request_id, tenant_id, feature, model_requested, logical_model,
                    model_config_version, trigger_type, quota_pool, repair_kind,
                    duration_ms, status, started_at
                ) values (
                    'businessrulekind0000000001', 1, 'DECOMPOSE', 'CHAT', 'CHAT',
                    0, 'USER', 'MANUAL', 'BUSINESS_RULE', 1, 'OK', timestamptz '2026-12-18 00:00:00+00'
                )
                """);
        execTenant(1, """
                insert into obs.llm_usage (
                    gateway_request_id, tenant_id, feature, model_requested, logical_model,
                    model_config_version, trigger_type, quota_pool, call_mode,
                    duration_ms, status, started_at
                ) values (
                    'mockcallmode00000000000001', 1, 'DECOMPOSE', 'CHAT', 'CHAT',
                    0, 'USER', 'MANUAL', 'MOCK', 1, 'OK', timestamptz '2026-12-18 00:00:00+00'
                )
                """);
        assertEquals("BUSINESS_RULE", column(1,
                "select repair_kind from obs.llm_usage where gateway_request_id = 'businessrulekind0000000001'"));
        assertEquals("MOCK", column(1,
                "select trim(call_mode) from obs.llm_usage where gateway_request_id = 'mockcallmode00000000000001'"));
    }

    @Test
    void splitConfirmRevertAndTraceShape() throws Exception {
        JsonNode done = done(split("{\"taskId\":1001}", null));
        assertFalse(done.has("mode"));
        assertTrue(done.get("references").toString().contains("1021"));
        long draftId = done.get("draftId").asLong();
        String traceId = done.get("traceId").asText();
        JsonNode draft = get("/api/ai/v1/drafts/" + draftId, employee);
        assertEquals("PENDING", draft.get("status").asText());
        assertEquals("澄清导出范围", draft.get("content").get("subtasks").get(0).get("title").asText());
        assertFalse(column(1, "select content::text from ai.draft where id = " + draftId).contains("澄清导出范围"));
        assertFalse(column(1, "select coalesce(model_final,'') from obs.ai_trace where trace_id = '" + traceId + "'").toLowerCase().contains("deepseek"));
        assertEquals("CHAT", column(1, "select model_final from obs.ai_trace where trace_id = '" + traceId + "'"));
        assertEquals("decompose.system@v1", column(1, "select prompt_version from obs.ai_trace where trace_id = '" + traceId + "'"));
        assertEquals("0", column(1, "select repair_retries::text from obs.llm_usage where trace_id = '" + traceId + "'"));
        String columns = column(1, "select string_agg(column_name, ',') from information_schema.columns where table_schema = 'obs' and table_name = 'ai_trace'");
        java.util.Set<String> names = java.util.Set.of(columns.split(","));
        assertTrue(names.contains("model_config_version"));
        assertTrue(names.contains("degrade_level"));
        assertFalse(names.contains("repair_retries"));
        assertFalse(names.contains("degrade_reason"));
        assertFalse(names.contains("guardrail_suspect"));
        assertFalse(names.contains("mode"));
        assertFalse(names.contains("key_fingerprint"));
        assertFalse(names.contains("api_key"));
        assertFalse(names.contains("prompt_text"));
        assertFalse(names.contains("raw_output"));

        JsonNode confirmed = postJson("/api/ai/v1/drafts/" + draftId + "/confirm", "{\"draftVersion\":0}", employee, 200);
        assertEquals("CONFIRMED", confirmed.get("status").asText());
        assertFalse(confirmed.get("committedIds").isEmpty());
        assertTrue(exchange.lastScopes().contains("task:write"));
        postJson("/api/ai/v1/drafts/" + draftId + "/confirm", "{\"draftVersion\":0}", employee, 409);
        JsonNode reverted = postJson("/api/ai/v1/drafts/" + draftId + "/revert", "{}", employee, 200);
        assertEquals("REVERTED", reverted.get("status").asText());
    }

    @Test
    void crossTenantDraftIsInvisibleEvenWithoutTenantPredicate() throws Exception {
        long draftId = done(split("{\"taskId\":1001}", null)).get("draftId").asLong();
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            exec(connection, "select set_config('app.tenant_id', '2', true)");
            assertEquals(0, count(connection, "select count(*) from ai.draft where id = " + draftId));
            assertEquals(0, count(connection, "select count(*) from ai.draft"));
            connection.rollback();
        }
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            assertThrows(SQLException.class, () -> count(connection, "select count(*) from ai.draft"));
            connection.rollback();
        }
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + "/api/ai/v1/drafts/" + draftId))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", bearer(42, 2, 7, "EMPLOYEE"))
                .GET().build();
        HttpResponse<String> hidden = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(404, hidden.statusCode(), hidden.body());
    }

    @Test
    void repairingTimeoutAndDegradeUseTheSseProtocol() throws Exception {
        List<Ev> repairing = split("{\"taskId\":1001}", "schema-repairing");
        int repairAt = indexOf(repairing, "status", "repairing");
        assertTrue(repairAt >= 0);
        assertTrue(repairing.subList(repairAt + 1, repairing.size()).stream()
                .filter(ev -> ev.name.equals("item"))
                .noneMatch(ev -> ev.data.contains("坏的依赖")));
        assertTrue(repairing.get(repairing.size() - 1).name.equals("done"));
        String traceId = mapper.readTree(repairing.get(repairing.size() - 1).data).get("traceId").asText();
        assertEquals("1", column(1, "select repair_retries::text from obs.llm_usage where trace_id = '" + traceId + "'"));
        assertEquals("SCHEMA", column(1, "select repair_kind from obs.llm_usage where trace_id = '" + traceId + "'"));

        List<Ev> exhausted = split("{\"taskId\":1001}", "repair-exhausted");
        assertTrue(exhausted.stream().anyMatch(ev -> ev.data.contains("repairing")));
        assertTrue(exhausted.stream().noneMatch(ev -> ev.name.equals("done")));
        assertTrue(exhausted.get(exhausted.size() - 1).data.contains("SCHEMA_INVALID"));

        List<Ev> idle = split("{\"taskId\":1001}", "idle-timeout");
        assertTrue(idle.get(idle.size() - 1).data.contains("TIMEOUT_IDLE"));
        List<Ev> total = split("{\"taskId\":1001}", "total-timeout");
        assertTrue(total.get(total.size() - 1).data.contains("TIMEOUT_TOTAL"));

        JsonNode degraded = done(split("{\"taskId\":1001}", "degrade-quota"));
        assertEquals("SIMPLIFIED", degraded.get("mode").asText());
        assertEquals("QUOTA_100", degraded.get("degradeReason").asText());
        assertEquals("QUOTA_100", column(1, "select degrade_reason from obs.llm_usage where trace_id = '" + degraded.get("traceId").asText() + "'"));
        assertEquals("RULE_TEMPLATE", column(1, "select degrade_level from obs.ai_trace where trace_id = '" + degraded.get("traceId").asText() + "'"));
        assertEquals("true", column(1, "select simplified_flag_sent::text from obs.ai_trace where trace_id = '" + degraded.get("traceId").asText() + "'"));

        JsonNode unavailable = done(split("{\"taskId\":1001}", "degrade-unavailable"));
        assertEquals("MODEL_UNAVAILABLE", unavailable.get("degradeReason").asText());
    }

    @Test
    void errorCodesInputMismatchDailyAndDraftLifecycle() throws Exception {
        JsonNode missing = postRaw("/api/ai/v1/split", "{\"title\":\"太短\"}", employee, "*/*", 400);
        assertEquals("INPUT_TOO_SHORT", missing.get("code").asText());
        HttpResponse<String> mismatch = send("/api/ai/v1/split", "{\"taskId\":1001}", employee, "application/json", "X-Tenant-Id", "9");
        assertEquals(400, mismatch.statusCode());
        assertTrue(mismatch.body().contains("IDENTITY_MISMATCH"));

        assertTrue(split("{\"taskId\":1001}", "forbidden").getLast().data.contains("FORBIDDEN_SCOPE"));
        assertTrue(split("{\"taskId\":1001}", "personal-access").getLast().data.contains("PERSONAL_ACCESS_REQUIRED"));
        assertTrue(split("{\"taskId\":1001}", "sample-suppressed").getLast().data.contains("SAMPLE_SUPPRESSED"));

        int before = gateway.streams();
        JsonNode quiet = done(split("{}", "no-activity", "/api/ai/v1/daily-report/draft"));
        assertEquals(before, gateway.streams());
        assertFalse(quiet.has("mode"));
        JsonNode quietDraft = get("/api/ai/v1/drafts/" + quiet.get("draftId").asLong(), employee);
        assertTrue(quietDraft.get("content").get("summary").asText().contains("没有系统活动"));

        JsonNode daily = done(split("{}", null, "/api/ai/v1/daily-report/draft"));
        assertFalse(daily.has("mode"));
        JsonNode dailyDraft = get("/api/ai/v1/drafts/" + daily.get("draftId").asLong(), employee);
        assertEquals("今天推进了日报导出。", dailyDraft.get("content").get("summary").asText());

        String marker = "MARKER_7f3a9c";
        JsonNode marked = done(split("{\"title\":\"自定义拆解\",\"description\":\"请为带水印的日报导出写清楚权限审计和分页，" + marker + "\"}", null));
        assertFalse(get("/api/ai/v1/drafts/" + marked.get("draftId").asLong(), employee).toString().contains(marker));
        assertFalse(column(1, "select content::text from ai.draft where id = " + marked.get("draftId").asLong()).contains(marker));
        assertFalse(column(1, "select coalesce(string_agg(payload::text, ''), '') from ai.outbox_event where trace_id = '" + marked.get("traceId").asText() + "'").contains(marker));
        assertFalse(column(1, "select coalesce(input_hash,'') from obs.llm_usage where trace_id = '" + marked.get("traceId").asText() + "'").contains(marker));

        long pending = done(split("{\"taskId\":1001}", null)).get("draftId").asLong();
        execTenant(1, "update ai.draft set created_at = now() - interval '25 hours' where id = " + pending);
        JsonNode ignored = get("/api/ai/v1/drafts/" + pending, employee);
        assertTrue(ignored.get("ignored").asBoolean());
        assertEquals("PENDING", ignored.get("status").asText());
        JsonNode late = postJson("/api/ai/v1/drafts/" + pending + "/confirm", "{\"draftVersion\":0}", employee, 200);
        assertEquals("CONFIRMED", late.get("status").asText());
        assertTrue(late.get("late").asBoolean());

        long expiring = done(split("{\"taskId\":1001}", null)).get("draftId").asLong();
        execTenant(1, "update ai.draft set expires_at = now() - interval '1 hour' where id = " + expiring);
        assertEquals("EXPIRED", get("/api/ai/v1/drafts/" + expiring, employee).get("status").asText());
        JsonNode expired = postJson("/api/ai/v1/drafts/" + expiring + "/confirm", "{\"draftVersion\":1}", employee, 422);
        assertEquals("DRAFT_EXPIRED", expired.get("code").asText());

        long discardId = done(split("{\"taskId\":1001}", null)).get("draftId").asLong();
        HttpResponse<String> discarded = send("/api/ai/v1/drafts/" + discardId + "/discard", "{}", employee, null, null, null);
        assertEquals(204, discarded.statusCode(), discarded.body());
        assertEquals("DISCARDED", get("/api/ai/v1/drafts/" + discardId, employee).get("status").asText());
        assertTrue(audits.events().stream().anyMatch(event ->
                "ai.draft.discard".equals(event.action()) && event.confirmedBy() != null
                        && "SELF".equals(event.dataScope()) && event.requestId() != null));
    }

    @Test
    void confirmRejectsOutOfScopeContentWithoutWriting() throws Exception {
        JsonNode done = done(split("{\"taskId\":1001}", null));
        long draftId = done.get("draftId").asLong();
        JsonNode draft = get("/api/ai/v1/drafts/" + draftId, employee);
        String body = mapper.writeValueAsString(mapper.createObjectNode()
                .put("draftVersion", draft.get("version").asInt())
                .set("content", draft.get("content").deepCopy()));
        com.fasterxml.jackson.databind.node.ObjectNode content = (com.fasterxml.jackson.databind.node.ObjectNode) mapper.readTree(body).get("content");
        content.putArray("references").add("T-9999");
        String rejected = mapper.createObjectNode().put("draftVersion", draft.get("version").asInt()).set("content", content).toString();
        JsonNode error = postJson("/api/ai/v1/drafts/" + draftId + "/confirm", rejected, employee, 422);
        assertEquals("REFERENCE_OUT_OF_SCOPE", error.get("code").asText());
        assertEquals("PENDING", get("/api/ai/v1/drafts/" + draftId, employee).get("status").asText());
        assertTrue(audits.events().stream().anyMatch(event ->
                "DENIED".equals(event.result()) && "ai.draft.confirm".equals(event.action()) && event.requestId() != null));
        assertTrue(writes.idempotencyKeys().stream().noneMatch(key -> key.contains("draft:" + draftId)));
    }

    @Test
    void confirmFailureIsCommittedAndRetryReusesIdempotencyKey() throws Exception {
        long draftId = done(split("{\"taskId\":1001}", null)).get("draftId").asLong();
        writes.failNextWrites(1);
        JsonNode failed = postJson("/api/ai/v1/drafts/" + draftId + "/confirm", "{\"draftVersion\":0}", employee, 422);
        assertEquals("COMMIT_FAILED", failed.get("code").asText());
        assertEquals("COMMIT_FAILED", get("/api/ai/v1/drafts/" + draftId, employee).get("status").asText());
        int version = get("/api/ai/v1/drafts/" + draftId, employee).get("version").asInt();
        JsonNode retried = postJson("/api/ai/v1/drafts/" + draftId + "/confirm",
                "{\"draftVersion\":" + version + "}", employee, 200);
        assertEquals("CONFIRMED", retried.get("status").asText());
        java.util.List<String> keys = writes.idempotencyKeys();
        assertTrue(keys.size() >= 2);
        assertEquals(keys.get(keys.size() - 2), keys.get(keys.size() - 1));
    }

    @Test
    void slowToolPlusRepairHitsTheRequestDeadline() throws Exception {
        long started = System.nanoTime();
        List<Ev> events = split("{\"taskId\":1001}", "slow-tool-and-repair");
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertTrue(events.get(events.size() - 1).data.contains("TIMEOUT_TOTAL"), events.toString());
        assertTrue(elapsedMs < 3500, "elapsedMs=" + elapsedMs);
    }

    @Test
    void aiRwCannotExecuteExpireDrafts() throws Exception {
        SQLException ex = assertThrows(SQLException.class, () -> {
            try (Connection connection = dataSource.getConnection();
                 java.sql.Statement statement = connection.createStatement()) {
                statement.execute("SELECT ai.expire_due_drafts()");
            }
        });
        assertEquals("42501", ex.getSQLState());
    }

    private List<Ev> split(String json, String scenario) throws Exception {
        return split(json, scenario, "/api/ai/v1/split");
    }

    private List<Ev> split(String json, String scenario, String path) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", employee)
                .header("Accept", "text/event-stream")
                .header("Content-Type", "application/json");
        if (scenario != null) {
            builder.header("X-Mock-Scenario", scenario);
        }
        HttpResponse<String> response = http.send(builder.POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        assertTrue(response.headers().firstValue("content-type").orElse("").startsWith("text/event-stream"));
        assertTrue(response.headers().firstValue("X-Trace-Id").isPresent());
        return parse(response.body());
    }

    private JsonNode done(List<Ev> events) throws Exception {
        Ev last = events.get(events.size() - 1);
        assertEquals("done", last.name, events.toString());
        return mapper.readTree(last.data);
    }

    private JsonNode postJson(String path, String json, String auth, int status) throws Exception {
        HttpResponse<String> response = send(path, json, auth, "application/json", null, null);
        assertEquals(status, response.statusCode(), response.body());
        if (response.body() == null || response.body().isBlank()) {
            return mapper.createObjectNode();
        }
        return mapper.readTree(response.body());
    }

    private JsonNode postRaw(String path, String json, String auth, String accept, int status) throws Exception {
        HttpResponse<String> response = send(path, json, auth, accept, null, null);
        assertEquals(status, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    private JsonNode get(String path, String auth) throws Exception {
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", auth)
                .GET().build();
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode(), response.body());
        return mapper.readTree(response.body());
    }

    private HttpResponse<String> send(String path, String json, String auth, String accept, String extra, String extraValue) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create("http://127.0.0.1:" + port + path))
                .timeout(Duration.ofSeconds(10))
                .header("Authorization", auth)
                .header("Content-Type", "application/json");
        if (accept != null) {
            builder.header("Accept", accept);
        }
        if (extra != null) {
            builder.header(extra, extraValue);
        }
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(json == null ? "{}" : json)).build(),
                HttpResponse.BodyHandlers.ofString());
    }

    private String bearer(long user, long tenant, long dept, String role) {
        String scope = switch (role) {
            case "SUPER_ADMIN" -> "ALL";
            case "DEPT_LEADER" -> "DEPT_AND_SUB";
            default -> "SELF";
        };
        UserPrincipal principal = new UserPrincipal(user, tenant, dept, role, 1, "张三", scope,
                "ALL".equals(scope) ? Set.of() : Set.of(dept));
        return "Bearer " + tokens.issue(principal, "local-demo-only-auth-secret", Instant.now().plus(Duration.ofHours(2)));
    }

    private String column(long tenant, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            exec(connection, "select set_config('app.tenant_id', '" + tenant + "', true)");
            try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
                rs.next();
                String value = rs.getString(1);
                connection.rollback();
                return value == null ? "" : value;
            }
        }
    }

    private void execTenant(long tenant, String sql) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            exec(connection, "select set_config('app.tenant_id', '" + tenant + "', true)");
            try (PreparedStatement ps = connection.prepareStatement(sql)) {
                ps.executeUpdate();
            }
            connection.commit();
        }
    }

    private static void exec(Connection connection, String sql) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.execute();
        }
    }

    private static int count(Connection connection, String sql) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            rs.next();
            return rs.getInt(1);
        }
    }

    private static int indexOf(List<Ev> events, String name, String needle) {
        for (int i = 0; i < events.size(); i++) {
            if (events.get(i).name.equals(name) && events.get(i).data.contains(needle)) {
                return i;
            }
        }
        return -1;
    }

    private static List<Ev> parse(String body) {
        List<Ev> events = new ArrayList<>();
        String name = "message";
        StringBuilder data = new StringBuilder();
        for (String raw : body.split("\n")) {
            String line = raw.stripTrailing();
            if (line.isEmpty()) {
                if (!data.isEmpty()) {
                    events.add(new Ev(name, data.toString()));
                    data.setLength(0);
                    name = "message";
                }
                continue;
            }
            if (line.startsWith("event:")) {
                name = line.substring(6).trim();
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) {
                    data.append('\n');
                }
                data.append(line.substring(5).trim());
            }
        }
        if (!data.isEmpty()) {
            events.add(new Ev(name, data.toString()));
        }
        return events;
    }

    private record Ev(String name, String data) {
    }
}
