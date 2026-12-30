package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.app.outbox.OutboxRelay;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.user.AccountProvisioner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TaskReportApiTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private OutboxRelay relay;

    private DirectorySeed seed;
    private DirectorySeed other;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "task");
        other = DirectorySeed.create(provisioner, "taskx");
    }

    @Test
    void boardMatchesFrontendContract() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String taskId = createTask(engineer, seed.engineerId, "看板任务", null);
        mockMvc.perform(get("/api/v1/tasks/board?dim=status").header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dim").value("status"))
                .andExpect(jsonPath("$.columns.length()").value(5))
                .andExpect(jsonPath("$.columns[0].status").value("TODO"))
                .andExpect(jsonPath("$.columns[1].status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.columns[2].status").value("PENDING_ACCEPT"))
                .andExpect(jsonPath("$.columns[3].status").value("DONE"))
                .andExpect(jsonPath("$.columns[4].status").value("CLOSED"))
                .andExpect(jsonPath("$.columns[0].tasks[?(@.id=='" + taskId + "')].title").value("看板任务"))
                .andExpect(jsonPath("$.columns[0].tasks[?(@.id=='" + taskId + "')].assignee.id").value(Long.toString(seed.engineerId)))
                .andExpect(jsonPath("$.columns[0].tasks[?(@.id=='" + taskId + "')].version").value(0));
        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(taskId))
                .andExpect(jsonPath("$.creator.id").value(Long.toString(seed.engineerId)))
                .andExpect(jsonPath("$.deptName").isString());
    }

    @Test
    void legalAndIllegalTransitionsAndSideEffects() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String leader = token(seed, seed.leaderEmail, null);
        String taskId = createTask(engineer, seed.engineerId, "流转任务", null);

        transit(engineer, taskId, "submit", 0, null, null)
                .andExpect(status().isConflict());
        JsonNode started = read(transit(engineer, taskId, "start", 0, null, null).andExpect(status().isOk()).andReturn());
        assertThat(started.get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(started.get("version").asInt()).isEqualTo(1);

        JsonNode submitted = read(transit(engineer, taskId, "submit", 1, null, null).andExpect(status().isOk()).andReturn());
        assertThat(submitted.get("status").asText()).isEqualTo("PENDING_ACCEPT");

        transit(engineer, taskId, "accept", 2, null, null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        transit(leader, taskId, "reject", 2, null, null)
                .andExpect(status().isUnprocessableEntity());
        JsonNode rejected = read(transit(leader, taskId, "reject", 2, "需要返工", null).andExpect(status().isOk()).andReturn());
        assertThat(rejected.get("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(rejected.get("lastReason").asText()).isEqualTo("需要返工");

        transit(engineer, taskId, "submit", 3, null, null).andExpect(status().isOk());
        JsonNode accepted = read(transit(leader, taskId, "accept", 4, null, null).andExpect(status().isOk()).andReturn());
        assertThat(accepted.get("status").asText()).isEqualTo("DONE");

        transit(leader, taskId, "close", 5, null, "CANCELLED")
                .andExpect(status().isConflict());
        transit(leader, taskId, "reopen", 5, null, null)
                .andExpect(status().isUnprocessableEntity());
        JsonNode reopened = read(transit(leader, taskId, "reopen", 5, "范围变化", null).andExpect(status().isOk()).andReturn());
        assertThat(reopened.get("status").asText()).isEqualTo("IN_PROGRESS");

        JsonNode closed = read(transit(leader, taskId, "close", 6, null, "ABANDONED").andExpect(status().isOk()).andReturn());
        assertThat(closed.get("status").asText()).isEqualTo("CLOSED");
        assertThat(closed.get("closeReason").asText()).isEqualTo("ABANDONED");
        transit(engineer, taskId, "start", 7, null, null).andExpect(status().isConflict());

        TenantContext.set(seed.tenantId);
        try {
            Integer transitions = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM biz.task_transition WHERE tenant_id = ? AND task_id = ?",
                    Integer.class, seed.tenantId, Long.parseLong(taskId)));
            Integer audits = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM audit.audit_log WHERE tenant_id = ? AND resource_id = ? AND result = 'SUCCESS'",
                    Integer.class, seed.tenantId, taskId));
            Integer events = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM biz.outbox_event WHERE tenant_id = ? AND aggregate_id = ?",
                    Integer.class, seed.tenantId, Long.parseLong(taskId)));
            Integer baseline = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM biz.task WHERE tenant_id = ? AND id = ? AND first_in_progress_at IS NOT NULL AND baseline_due_date IS NOT NULL AND completed_at IS NULL AND rework_count = 1",
                    Integer.class, seed.tenantId, Long.parseLong(taskId)));
            assertThat(transitions).isGreaterThanOrEqualTo(8);
            assertThat(audits).isGreaterThanOrEqualTo(7);
            assertThat(events).isGreaterThanOrEqualTo(7);
            assertThat(baseline).isEqualTo(1);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void parentSubmitBlockedUntilChildrenFinish() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String parentId = createTask(engineer, seed.engineerId, "父任务", null);
        createTask(engineer, seed.engineerId, "子任务", parentId);
        transit(engineer, parentId, "start", 0, null, null).andExpect(status().isOk());
        transit(engineer, parentId, "submit", 1, null, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("子任务未全部完成或关闭，无法提交验收"));
        TenantContext.set(seed.tenantId);
        try {
            Boolean leaf = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT is_leaf FROM biz.task WHERE tenant_id = ? AND id = ?",
                    Boolean.class, seed.tenantId, Long.parseLong(parentId)));
            assertThat(leaf).isFalse();
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void optimisticLockAndIdempotentReplay() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String taskId = createTask(engineer, seed.engineerId, "锁任务", null);
        transit(engineer, taskId, "start", 9, null, null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));
        String key = "idem-" + UUID.randomUUID();
        MvcResult first = mockMvc.perform(post("/api/v1/tasks/" + taskId + "/actions/start")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andReturn();
        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/actions/start")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", key)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(result -> assertThat(result.getResponse().getHeader("X-Idempotent-Replay")).isEqualTo("true"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .isEqualTo(first.getResponse().getContentAsString()));
    }

    @Test
    void dueChangeResetsBaselineOnlyForApprovedRequirementChange() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String leader = token(seed, seed.leaderEmail, null);
        String taskId = createTask(engineer, seed.engineerId, "改期任务", null);
        transit(engineer, taskId, "start", 0, null, null).andExpect(status().isOk());

        JsonNode delay = read(mockMvc.perform(post("/api/v1/tasks/" + taskId + "/due-changes")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "due-delay-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "newDueDate", LocalDate.now().plusDays(10).toString(),
                                "reasonType", "DELAY",
                                "reason", "普通延后"))))
                .andExpect(status().isOk())
                .andReturn());
        mockMvc.perform(post("/api/v1/due-changes/" + delay.get("id").asText() + "/approve")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "due-delay-ok-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resetsBaseline").value(false));

        JsonNode change = read(mockMvc.perform(post("/api/v1/tasks/" + taskId + "/due-changes")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "due-req-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "newDueDate", LocalDate.now().plusDays(20).toString(),
                                "reasonType", "REQUIREMENT_CHANGE",
                                "reason", "需求变更"))))
                .andExpect(status().isOk())
                .andReturn());
        mockMvc.perform(post("/api/v1/due-changes/" + change.get("id").asText() + "/approve")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "due-req-ok-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.resetsBaseline").value(true));

        TenantContext.set(seed.tenantId);
        try {
            LocalDate baseline = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT baseline_due_date FROM biz.task WHERE tenant_id = ? AND id = ?",
                    LocalDate.class, seed.tenantId, Long.parseLong(taskId)));
            LocalDate due = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT due_date FROM biz.task WHERE tenant_id = ? AND id = ?",
                    LocalDate.class, seed.tenantId, Long.parseLong(taskId)));
            assertThat(due).isEqualTo(LocalDate.now().plusDays(20));
            assertThat(baseline).isEqualTo(LocalDate.now().plusDays(20));
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void dailyReportUniqueAndOwnerSubmit() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String leader = token(seed, seed.leaderEmail, null);
        String sales = token(seed, seed.salesEmail, null);
        LocalDate day = LocalDate.now();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("reportDate", day.toString());
        body.put("problems", "");
        body.put("tomorrowPlan", "继续");
        body.put("items", java.util.List.of(Map.of("content", "开发", "hours", 2.0)));
        JsonNode created = read(mockMvc.perform(post("/api/v1/reports")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "report-create-" + day)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn());
        mockMvc.perform(post("/api/v1/reports")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "report-create-again-" + day)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(created.get("id").asText()));

        mockMvc.perform(post("/api/v1/reports/" + created.get("id").asText() + "/submit")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "report-leader-submit-" + day))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/reports/" + created.get("id").asText() + "/submit")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "report-submit-" + day))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUBMITTED"));
        mockMvc.perform(post("/api/v1/reports/" + created.get("id").asText() + "/review")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "report-review-" + day)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comment\":\"已阅\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reviewerId").value(Long.toString(seed.leaderId)));
        mockMvc.perform(get("/api/v1/reports").header("Authorization", "Bearer " + sales))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(0));
    }

    @Test
    void crossTenantTaskIsHiddenAndOutboxPublishes() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String outsider = token(other, other.engineerEmail, null);
        String taskId = createTask(engineer, seed.engineerId, "隔离任务", null);
        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + outsider))
                .andExpect(status().isNotFound());

        int published = relay.publishPending();
        assertThat(published).isGreaterThan(0);
        TenantContext.set(seed.tenantId);
        try {
            Integer unpublished = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM biz.outbox_event WHERE tenant_id = ? AND published_at IS NULL",
                    Integer.class, seed.tenantId));
            Integer publishedRows = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM biz.outbox_event WHERE tenant_id = ? AND published_at IS NOT NULL",
                    Integer.class, seed.tenantId));
            assertThat(unpublished).isZero();
            assertThat(publishedRows).isGreaterThan(0);
        } finally {
            TenantContext.clear();
        }
        waitForBizEvents(seed.tenantId);
    }

    private void waitForBizEvents(long tenantId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            try (java.sql.Connection connection = java.sql.DriverManager.getConnection(
                    POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
                 java.sql.PreparedStatement query = connection.prepareStatement(
                         "SELECT count(*) FROM obs.biz_event WHERE tenant_id = ? AND event_type = 'task.created'")) {
                query.setLong(1, tenantId);
                try (java.sql.ResultSet rs = query.executeQuery()) {
                    if (rs.next() && rs.getInt(1) > 0) {
                        return;
                    }
                }
            }
            Thread.sleep(200);
        }
        throw new AssertionError("Outbox 事件未落入 obs.biz_event");
    }

    private org.springframework.test.web.servlet.ResultActions transit(
            String token, String taskId, String action, int version, String reason, String closeReason) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", version);
        if (reason != null) {
            body.put("reason", reason);
        }
        if (closeReason != null) {
            body.put("closeReason", closeReason);
        }
        return mockMvc.perform(post("/api/v1/tasks/" + taskId + "/actions/" + action)
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", action + "-" + taskId + "-" + version + "-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private String createTask(String token, long assigneeId, String title, String parentId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("description", title);
        body.put("priority", "P2");
        body.put("assigneeId", Long.toString(assigneeId));
        body.put("dueDate", LocalDate.now().plusDays(3).toString());
        if (parentId != null) {
            body.put("parentId", parentId);
        }
        MvcResult result = mockMvc.perform(post("/api/v1/tasks")
                        .header("Authorization", "Bearer " + token)
                        .header("Idempotency-Key", "create-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText();
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }

    private String token(DirectorySeed directory, String email, String otp) throws Exception {
        var body = new LinkedHashMap<String, String>();
        body.put("tenantCode", directory.tenantCode);
        body.put("email", email);
        body.put("password", directory.password);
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
}
