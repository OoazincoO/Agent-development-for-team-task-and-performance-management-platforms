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

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class EfficiencyStatsApiTest extends AbstractIntegrationTest {

    private static final LocalDate FROM = LocalDate.of(2026, 12, 1);
    private static final LocalDate TO = LocalDate.of(2026, 12, 31);
    private static final LocalDate DUE = LocalDate.of(2026, 12, 15);

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;

    private final AtomicLong ids = new AtomicLong(8_100_000_000_000L);
    private DirectorySeed seed;
    private DirectorySeed other;

    @BeforeAll
    void seed() throws Exception {
        seed = DirectorySeed.create(provisioner, "eff");
        other = DirectorySeed.create(provisioner, "effo");
        Instant created = Instant.parse("2026-12-01T01:00:00Z");
        Instant started = Instant.parse("2026-12-02T01:00:00Z");
        Instant submitted = Instant.parse("2026-12-10T01:00:00Z");
        Instant completed = Instant.parse("2026-12-12T01:00:00Z");
        Instant lateSubmit = Instant.parse("2026-12-16T01:00:00Z");

        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "DONE", null,
                DUE, DUE, created, started, submitted, submitted, completed);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "DONE", null,
                DUE, DUE, created, started, lateSubmit, lateSubmit, Instant.parse("2026-12-18T01:00:00Z"));
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "TODO", null,
                DUE, DUE, created, null, null, null, null);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "CLOSED", "ABANDONED",
                DUE, DUE, created, started, null, null, null);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "CLOSED", "CANCELLED",
                DUE, DUE, created, null, null, null, null);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "CLOSED", "DUPLICATE",
                DUE, DUE, created, null, null, null, null);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "CLOSED", "INVALID",
                DUE, DUE, created, null, null, null, null);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "CLOSED", "MERGED",
                DUE, DUE, created, null, null, null, null);
        insertTask(seed, nextId(), seed.engineerId, seed.engineeringDeptId, "DONE", null,
                DUE, DUE, created, started, submitted, submitted, completed);

        long postponed = nextId();
        insertTask(seed, postponed, seed.engineerId, seed.engineeringDeptId, "IN_PROGRESS", null,
                LocalDate.of(2026, 12, 20), DUE, created, started, null, null, null);
        insertDueChange(seed, nextId(), postponed, DUE, LocalDate.of(2026, 12, 20),
                "DELAY", false, Instant.parse("2026-12-08T01:00:00Z"));

        long reset = nextId();
        insertTask(seed, reset, seed.engineerId, seed.engineeringDeptId, "IN_PROGRESS", null,
                LocalDate.of(2026, 12, 22), LocalDate.of(2026, 12, 22), created, started, null, null, null);
        insertDueChange(seed, nextId(), reset, DUE, LocalDate.of(2026, 12, 22),
                "REQUIREMENT_CHANGE", true, Instant.parse("2026-12-09T01:00:00Z"));

        insertTask(seed, nextId(), seed.salesId, seed.salesDeptId, "TODO", null,
                DUE, DUE, created, null, null, null, null);
        insertTask(other, nextId(), other.engineerId, other.engineeringDeptId, "TODO", null,
                DUE, DUE, created, null, null, null, null);
    }

    @Test
    void overviewAppliesDenominatorAndBaselineResetRules() throws Exception {
        String admin = token(seed, seed.adminEmail, seed.adminOtp());
        JsonNode body = read(mockMvc.perform(get("/api/v1/stats/efficiency")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .param("dueBasis", "CURRENT")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andReturn());

        assertThat(body.get("statusBreakdown").get("DONE").asInt()).isGreaterThanOrEqualTo(3);
        JsonNode completion = body.get("completion");
        assertThat(completion.get("denominator").asInt()).isEqualTo(8);
        assertThat(completion.get("numerator").asInt()).isEqualTo(3);
        assertThat(completion.get("sampleInsufficient").asBoolean()).isFalse();
        assertThat(completion.get("rate").asDouble()).isEqualTo(3.0 / 8.0);

        JsonNode delay = body.get("delay");
        assertThat(delay.get("denominator").asInt()).isEqualTo(8);
        assertThat(delay.get("numerator").asInt()).isGreaterThanOrEqualTo(3);

        JsonNode changes = body.get("deadlineChanges");
        assertThat(changes.get("requirementChangeBaselineResets").asInt()).isEqualTo(1);
        assertThat(changes.get("otherPostponements").asInt()).isEqualTo(1);
        assertThat(changes.get("postponedTasks").asInt()).isEqualTo(2);

        mockMvc.perform(get("/api/v1/stats/efficiency/trends")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .param("grain", "MONTH")
                        .header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk());
    }

    @Test
    void employeeScopeHidesOtherDepartmentsAndOtherTenants() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String sales = token(seed, seed.salesEmail, null);
        String outsider = token(other, other.adminEmail, other.adminOtp());

        JsonNode engineerView = read(mockMvc.perform(get("/api/v1/stats/efficiency")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .param("dueBasis", "CURRENT")
                        .header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andReturn());
        JsonNode salesView = read(mockMvc.perform(get("/api/v1/stats/efficiency")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .param("dueBasis", "CURRENT")
                        .header("Authorization", "Bearer " + sales))
                .andExpect(status().isOk())
                .andReturn());
        JsonNode otherView = read(mockMvc.perform(get("/api/v1/stats/efficiency")
                        .param("from", FROM.toString())
                        .param("to", TO.toString())
                        .param("dueBasis", "CURRENT")
                        .header("Authorization", "Bearer " + outsider))
                .andExpect(status().isOk())
                .andReturn());

        assertThat(engineerView.get("completion").get("denominator").asInt()).isEqualTo(7);
        assertThat(salesView.get("statusBreakdown").get("TODO").asInt()).isEqualTo(1);
        assertThat(salesView.get("completion").get("denominator").asInt()).isEqualTo(1);
        assertThat(otherView.get("statusBreakdown").get("TODO").asInt()).isEqualTo(1);
        assertThat(otherView.get("completion").get("denominator").asInt()).isEqualTo(1);

        mockMvc.perform(get("/api/v1/stats/efficiency")).andExpect(status().isUnauthorized());
    }

    private long nextId() {
        return ids.incrementAndGet();
    }

    private void insertTask(
            DirectorySeed tenant,
            long id,
            long assigneeId,
            long deptId,
            String status,
            String closeReason,
            LocalDate dueDate,
            LocalDate baselineDue,
            Instant createdAt,
            Instant firstInProgress,
            Instant lastSubmitted,
            Instant acceptedSubmitted,
            Instant completedAt) throws Exception {
        try (Connection connection = migrator();
             PreparedStatement insert = connection.prepareStatement(
                     """
                     INSERT INTO biz.task (
                         tenant_id, id, title, status, priority, assignee_id, dept_id, creator_id,
                         due_date, baseline_due_date, close_reason, is_leaf, is_backfill, source,
                         created_at, first_in_progress_at, last_submitted_at, accepted_submitted_at,
                         completed_at, closed_at, version, deleted
                     ) VALUES (?, ?, ?, ?, 'P2', ?, ?, ?, ?, ?, ?, true, false, 'MANUAL',
                         ?, ?, ?, ?, ?, ?, 0, false)
                     """)) {
            insert.setLong(1, tenant.tenantId);
            insert.setLong(2, id);
            insert.setString(3, "stats-" + id);
            insert.setString(4, status);
            insert.setLong(5, assigneeId);
            insert.setLong(6, deptId);
            insert.setLong(7, assigneeId);
            insert.setObject(8, dueDate);
            insert.setObject(9, baselineDue);
            insert.setString(10, closeReason);
            insert.setTimestamp(11, Timestamp.from(createdAt));
            insert.setTimestamp(12, firstInProgress == null ? null : Timestamp.from(firstInProgress));
            insert.setTimestamp(13, lastSubmitted == null ? null : Timestamp.from(lastSubmitted));
            insert.setTimestamp(14, acceptedSubmitted == null ? null : Timestamp.from(acceptedSubmitted));
            insert.setTimestamp(15, completedAt == null ? null : Timestamp.from(completedAt));
            insert.setTimestamp(16, "CLOSED".equals(status) ? Timestamp.from(createdAt.plusSeconds(3600)) : null);
            insert.executeUpdate();
        }
    }

    private void insertDueChange(
            DirectorySeed tenant,
            long id,
            long taskId,
            LocalDate oldDue,
            LocalDate newDue,
            String reasonType,
            boolean resets,
            Instant decidedAt) throws Exception {
        try (Connection connection = migrator();
             PreparedStatement insert = connection.prepareStatement(
                     """
                     INSERT INTO biz.task_due_change (
                         tenant_id, id, task_id, old_due_date, new_due_date, reason_type, reason,
                         applicant_id, approver_id, status, resets_baseline, decided_at
                     ) VALUES (?, ?, ?, ?, ?, ?, 'stats', ?, ?, 'APPLIED', ?, ?)
                     """)) {
            insert.setLong(1, tenant.tenantId);
            insert.setLong(2, id);
            insert.setLong(3, taskId);
            insert.setObject(4, oldDue);
            insert.setObject(5, newDue);
            insert.setString(6, reasonType);
            insert.setLong(7, tenant.engineerId);
            insert.setLong(8, tenant.leaderId);
            insert.setBoolean(9, resets);
            insert.setTimestamp(10, Timestamp.from(decidedAt));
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
