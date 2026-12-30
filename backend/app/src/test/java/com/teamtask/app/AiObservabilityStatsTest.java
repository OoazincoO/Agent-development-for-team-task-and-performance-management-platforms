package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.user.AccountProvisioner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiObservabilityStatsTest extends AbstractIntegrationTest {

    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);
    private static final Instant STARTED = Instant.parse("2026-12-15T02:00:00Z");

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;

    private DirectorySeed seed;
    private DirectorySeed other;

    @BeforeAll
    void seed() throws Exception {
        seed = DirectorySeed.create(provisioner, "aiobs");
        other = DirectorySeed.create(provisioner, "aiobso");
        insertUsage(seed, "01ARZ3NDEKTSV4RRFFQ69G5FA1", seed.engineeringDeptId, "LIVE", "CHAT",
                "OK", null, 100, 40, "0.120000", 800);
        insertUsage(seed, "01ARZ3NDEKTSV4RRFFQ69G5FA2", seed.engineeringDeptId, "RECORD", "REASONER",
                "OK", null, 80, 20, "0.080000", 900);
        insertUsage(seed, "01ARZ3NDEKTSV4RRFFQ69G5FA3", seed.engineeringDeptId, "LIVE", "CHAT",
                "OK", "FAST_MODEL", 50, 10, "0.030000", 700);
        insertUsage(seed, "01ARZ3NDEKTSV4RRFFQ69G5FA4", seed.engineeringDeptId, "MOCK", "CHAT",
                "OK", null, 999, 999, "9.000000", 100);
        insertUsage(seed, "01ARZ3NDEKTSV4RRFFQ69G5FA5", seed.engineeringDeptId, "REPLAY", "CHAT",
                "OK", null, 888, 888, "0.000000", 100);
        insertUsage(seed, "01ARZ3NDEKTSV4RRFFQ69G5FA6", seed.salesDeptId, "LIVE", "CHAT",
                "OK", null, 10, 5, "0.010000", 500);
        insertUsage(other, "01ARZ3NDEKTSV4RRFFQ69G5FA7", other.engineeringDeptId, "LIVE", "CHAT",
                "OK", null, 70, 30, "0.070000", 600);

        insertTrace(seed, "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa", seed.engineeringDeptId, 1200, false);
        insertTrace(seed, "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb", seed.engineeringDeptId, 2400, false);
        insertTrace(seed, "cccccccccccccccccccccccccccccccc", seed.engineeringDeptId, 100, true);
        insertTrace(other, "dddddddddddddddddddddddddddddddd", other.engineeringDeptId, 1800, false);
    }

    @Test
    void realModelSuccessAndCostExcludeMockAndReplay() throws Exception {
        String admin = token(seed, seed.adminEmail, seed.adminOtp());
        JsonNode body = read(mockMvc.perform(get("/api/v1/stats/ai")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andReturn());

        assertThat(body.has("mode")).isFalse();
        assertThat(body.toString()).doesNotContain("apiKey").doesNotContain("api_key").doesNotContain("secret");
        assertThat(body.get("callVolume").asInt()).isEqualTo(6);
        assertThat(body.get("callVolumeByCallMode").get("MOCK").asInt()).isEqualTo(1);
        assertThat(body.get("callVolumeByCallMode").get("REPLAY").asInt()).isEqualTo(1);
        assertThat(body.get("realModelCalls").asInt()).isEqualTo(4);
        assertThat(body.get("realModelOk").asInt()).isEqualTo(3);
        assertThat(body.get("realModelSuccessRate").asDouble()).isEqualTo(0.75);
        assertThat(body.get("inputTokens").asLong()).isEqualTo(240);
        assertThat(body.get("outputTokens").asLong()).isEqualTo(75);
        assertThat(new BigDecimal(body.get("costCny").asText())).isEqualByComparingTo("0.240000");
        assertThat(body.get("degradation").get("FAST_MODEL").asInt()).isEqualTo(1);
        assertThat(body.get("latencyP50Ms").asInt()).isGreaterThan(0);

        JsonNode chat = null;
        for (JsonNode slice : body.get("byLogicalModel")) {
            assertThat(slice.has("mode")).isFalse();
            if ("CHAT".equals(slice.get("logicalModel").asText())) {
                chat = slice;
            }
            if ("REASONER".equals(slice.get("logicalModel").asText())) {
                assertThat(slice.get("displayName").asText()).isEqualTo("推理模型");
            }
        }
        assertThat(chat).isNotNull();
        assertThat(chat.get("displayName").asText()).isEqualTo("对话模型");
        assertThat(chat.get("realModelCalls").asInt()).isEqualTo(3);

        mockMvc.perform(get("/api/v1/stats/ai/trends")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .param("grain", "DAY")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
    }

    @Test
    void employeeCannotReadAiCostAndTenantsStayIsolated() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String leader = token(seed, seed.leaderEmail, null);
        String outsider = token(other, other.adminEmail, other.adminOtp());

        mockMvc.perform(get("/api/v1/stats/ai")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .header("Authorization", "Bearer " + engineer))
                .andExpect(status().isForbidden());

        JsonNode leaderView = read(mockMvc.perform(get("/api/v1/stats/ai")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .header("Authorization", "Bearer " + leader))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(leaderView.get("realModelCalls").asInt()).isEqualTo(3);
        assertThat(new BigDecimal(leaderView.get("costCny").asText())).isEqualByComparingTo("0.230000");

        JsonNode otherView = read(mockMvc.perform(get("/api/v1/stats/ai")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .header("Authorization", "Bearer " + outsider))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(otherView.get("realModelCalls").asInt()).isEqualTo(1);
        assertThat(new BigDecimal(otherView.get("costCny").asText())).isEqualByComparingTo("0.070000");
    }

    private void insertUsage(
            DirectorySeed tenant,
            String requestId,
            long deptId,
            String callMode,
            String logicalModel,
            String status,
            String degradeReason,
            int inputTokens,
            int outputTokens,
            String cost,
            int durationMs) throws Exception {
        try (Connection connection = migrator();
             PreparedStatement insert = connection.prepareStatement(
                     """
                     INSERT INTO obs.llm_usage (
                         gateway_request_id, tenant_id, dept_id, feature, model_requested, logical_model,
                         model_config_version, call_mode, trigger_type, quota_pool,
                         input_tokens, prompt_cache_hit_tokens, prompt_cache_miss_tokens, output_tokens,
                         degrade_reason, cost, duration_ms, status, started_at
                     ) VALUES (?, ?, ?, 'DECOMPOSE', ?, ?, 1, ?, 'USER', 'MANUAL',
                         ?, 0, ?, ?, ?, ?, ?, ?, ?)
                     """)) {
            insert.setString(1, requestId);
            insert.setLong(2, tenant.tenantId);
            insert.setLong(3, deptId);
            insert.setString(4, logicalModel);
            insert.setString(5, logicalModel);
            insert.setString(6, callMode);
            insert.setInt(7, inputTokens);
            insert.setInt(8, inputTokens);
            insert.setInt(9, outputTokens);
            insert.setString(10, degradeReason);
            insert.setBigDecimal(11, new BigDecimal(cost));
            insert.setInt(12, durationMs);
            insert.setString(13, status);
            insert.setTimestamp(14, Timestamp.from(STARTED));
            insert.executeUpdate();
        }
    }

    private void insertTrace(DirectorySeed tenant, String traceId, long deptId, int durationMs, boolean replay)
            throws Exception {
        try (Connection connection = migrator();
             PreparedStatement insert = connection.prepareStatement(
                     """
                     INSERT INTO obs.ai_trace (
                         trace_id, tenant_id, feature, trigger_type, dept_id, is_replay,
                         duration_ms, status, started_at
                     ) VALUES (?, ?, 'DECOMPOSE', 'USER', ?, ?, ?, 'OK', ?)
                     """)) {
            insert.setString(1, traceId);
            insert.setLong(2, tenant.tenantId);
            insert.setLong(3, deptId);
            insert.setBoolean(4, replay);
            insert.setInt(5, durationMs);
            insert.setTimestamp(6, Timestamp.from(STARTED));
            insert.executeUpdate();
        }
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String token(DirectorySeed tenant, String email, String otp) throws Exception {
        var body = new LinkedHashMap<String, String>();
        body.put("tenantCode", tenant.tenantCode);
        body.put("email", email);
        body.put("password", tenant.password);
        if (otp != null) {
            body.put("otp", otp);
        }
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private static Connection migrator() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }
}
