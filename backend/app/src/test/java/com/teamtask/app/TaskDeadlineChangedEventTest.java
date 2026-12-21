package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.app.outbox.OutboxRelay;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.user.AccountProvisioner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 改期事件必须能按 V202 的 {@code obs.biz_event.event_type} CHECK 落库。
 * #17 的中继只把 Outbox 投到 RabbitMQ，不会写入 {@code obs.biz_event}；
 * 本测试走任务 API → Outbox → 中继，再按统计消费端的写法把同一条事件插入真实约束下的表。
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TaskDeadlineChangedEventTest extends AbstractIntegrationTest {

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
    @Autowired
    private RabbitTemplate rabbit;

    private DirectorySeed seed;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "deadline");
    }

    @Test
    void rescheduleEventCanBeStoredInBizEventUnderV202Constraint() throws Exception {
        assertMigratedThroughV202AndV208();
        assertV202AcceptsDeadlineChangedOnly();

        String engineer = token(seed.engineerEmail);
        String leader = token(seed.leaderEmail);
        String taskId = createTask(engineer, seed.engineerId, "改期落库任务");
        LocalDate oldDue = LocalDate.now().plusDays(3);
        LocalDate newDue = LocalDate.now().plusDays(12);

        JsonNode requested = read(mockMvc.perform(post("/api/v1/tasks/" + taskId + "/due-changes")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "deadline-req-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "newDueDate", newDue.toString(),
                                "reasonType", "DELAY",
                                "reason", "普通延后"))))
                .andExpect(status().isOk())
                .andReturn());
        mockMvc.perform(post("/api/v1/due-changes/" + requested.get("id").asText() + "/approve")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "deadline-ok-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true}"))
                .andExpect(status().isOk());

        OutboxEvent produced = loadDeadlineChangedOutbox(Long.parseLong(taskId));
        assertThat(produced.eventType()).isEqualTo("task.deadline_changed");
        JsonNode payload = objectMapper.readTree(produced.payload());
        assertThat(payload.get("old_due_date").asText()).isEqualTo(oldDue.toString());
        assertThat(payload.get("new_due_date").asText()).isEqualTo(newDue.toString());
        assertThat(payload.get("reason_type").asText()).isEqualTo("DELAY");
        assertThat(payload.get("changed_by").asLong()).isEqualTo(seed.leaderId);
        assertThat(payload.get("approved_by").asLong()).isEqualTo(seed.leaderId);
        assertThat(payload.get("resets_baseline").asBoolean()).isFalse();

        int published = relay.publishPending();
        assertThat(published).isGreaterThan(0);
        Message relayed = receiveDeadlineChanged();
        assertThat(relayed).isNotNull();
        assertThat(relayed.getMessageProperties().getReceivedRoutingKey()).isEqualTo("task.deadline_changed");
        JsonNode relayedPayload = objectMapper.readTree(new String(relayed.getBody(), StandardCharsets.UTF_8));
        assertThat(relayedPayload.get("old_due_date").asText()).isEqualTo(oldDue.toString());
        assertThat(relayedPayload.get("new_due_date").asText()).isEqualTo(newDue.toString());
        assertThat(relayedPayload.get("reason_type").asText()).isEqualTo("DELAY");
        assertThat(relayedPayload.get("changed_by").asLong()).isEqualTo(seed.leaderId);
        assertThat(relayedPayload.get("approved_by").asLong()).isEqualTo(seed.leaderId);
        assertThat(relayedPayload.get("resets_baseline").asBoolean()).isFalse();

        insertBizEvent(
                seed.tenantId,
                produced.id(),
                produced.eventType(),
                produced.createdAt(),
                seed.leaderId,
                seed.engineeringDeptId,
                Long.parseLong(taskId),
                produced.payload());

        try (Connection connection = migratorConnection();
             PreparedStatement query = connection.prepareStatement(
                     """
                     SELECT event_type, source, task_id, props::text
                     FROM obs.biz_event
                     WHERE tenant_id = ? AND event_id = ?
                     """)) {
            setTenantRole(connection, seed.tenantId);
            query.setLong(1, seed.tenantId);
            query.setLong(2, produced.id());
            try (ResultSet rs = query.executeQuery()) {
                assertThat(rs.next()).isTrue();
                assertThat(rs.getString("event_type")).isEqualTo("task.deadline_changed");
                assertThat(rs.getString("source")).isEqualTo("OUTBOX");
                assertThat(rs.getLong("task_id")).isEqualTo(Long.parseLong(taskId));
                JsonNode stored = objectMapper.readTree(rs.getString("props"));
                assertThat(stored.get("old_due_date").asText()).isEqualTo(oldDue.toString());
                assertThat(stored.get("new_due_date").asText()).isEqualTo(newDue.toString());
                assertThat(stored.get("reason_type").asText()).isEqualTo("DELAY");
                assertThat(stored.get("changed_by").asLong()).isEqualTo(seed.leaderId);
                assertThat(stored.get("approved_by").asLong()).isEqualTo(seed.leaderId);
                assertThat(stored.get("resets_baseline").asBoolean()).isFalse();
                assertThat(rs.next()).isFalse();
            } finally {
                resetTenantRole(connection);
            }
        }

        assertThatThrownBy(() -> insertBizEvent(
                seed.tenantId,
                produced.id() + 1,
                "task.due_changed",
                produced.createdAt(),
                seed.leaderId,
                seed.engineeringDeptId,
                Long.parseLong(taskId),
                produced.payload()))
                .isInstanceOf(SQLException.class)
                .extracting(ex -> ((SQLException) ex).getSQLState())
                .isEqualTo("23514");
    }

    private void assertMigratedThroughV202AndV208() throws Exception {
        try (Connection connection = migratorConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     """
                     SELECT version
                     FROM flyway_schema_history
                     WHERE success AND version IN ('202', '208')
                     ORDER BY version
                     """)) {
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("202");
            assertThat(rs.next()).isTrue();
            assertThat(rs.getString(1)).isEqualTo("208");
            assertThat(rs.next()).isFalse();
        }
    }

    private void assertV202AcceptsDeadlineChangedOnly() throws Exception {
        try (Connection connection = migratorConnection();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery(
                     """
                     SELECT pg_get_constraintdef(c.oid)
                     FROM pg_constraint c
                     JOIN pg_class t ON t.oid = c.conrelid
                     JOIN pg_namespace n ON n.oid = t.relnamespace
                     WHERE n.nspname = 'obs' AND t.relname = 'biz_event' AND c.conname = 'chk_biz_event_type'
                     """)) {
            assertThat(rs.next()).isTrue();
            String definition = rs.getString(1);
            assertThat(definition).contains("task.deadline_changed");
            assertThat(definition).doesNotContain("task.due_changed");
        }
    }

    private OutboxEvent loadDeadlineChangedOutbox(long taskId) {
        TenantContext.set(seed.tenantId);
        try {
            return transactionTemplate.execute(status -> jdbc.query(
                    """
                    SELECT id, event_type, payload::text, created_at
                    FROM biz.outbox_event
                    WHERE tenant_id = ? AND aggregate_id = ? AND event_type = 'task.deadline_changed'
                    ORDER BY created_at, id
                    """,
                    rs -> {
                        assertThat(rs.next()).isTrue();
                        OutboxEvent event = new OutboxEvent(
                                rs.getLong("id"),
                                rs.getString("event_type"),
                                rs.getString("payload"),
                                rs.getTimestamp("created_at"));
                        assertThat(rs.next()).isFalse();
                        return event;
                    },
                    seed.tenantId, taskId));
        } finally {
            TenantContext.clear();
        }
    }

    private Message receiveDeadlineChanged() {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            Message message = rabbit.receive("metrics.events", 500);
            if (message == null) {
                continue;
            }
            if ("task.deadline_changed".equals(message.getMessageProperties().getReceivedRoutingKey())) {
                return message;
            }
        }
        return null;
    }

    private void insertBizEvent(
            long tenantId,
            long eventId,
            String eventType,
            Timestamp occurredAt,
            long userId,
            long deptId,
            long taskId,
            String props) throws SQLException {
        try (Connection connection = migratorConnection()) {
            setTenantRole(connection, tenantId);
            try (PreparedStatement insert = connection.prepareStatement(
                    """
                    INSERT INTO obs.biz_event (
                        event_id, tenant_id, event_type, source, occurred_at,
                        user_id, dept_id, task_id, props
                    ) VALUES (?, ?, ?, 'OUTBOX', ?, ?, ?, ?, CAST(? AS jsonb))
                    """)) {
                insert.setLong(1, eventId);
                insert.setLong(2, tenantId);
                insert.setString(3, eventType);
                insert.setTimestamp(4, occurredAt);
                insert.setLong(5, userId);
                insert.setLong(6, deptId);
                insert.setLong(7, taskId);
                insert.setString(8, props);
                insert.executeUpdate();
            } finally {
                resetTenantRole(connection);
            }
        }
    }

    private static void setTenantRole(Connection connection, long tenantId) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET ROLE tpm_app");
        }
        try (PreparedStatement tenant = connection.prepareStatement("SELECT set_config('app.tenant_id', ?, false)")) {
            tenant.setString(1, Long.toString(tenantId));
            tenant.execute();
        }
    }

    private static void resetTenantRole(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("RESET ROLE");
            statement.execute("RESET app.tenant_id");
        }
    }

    private static Connection migratorConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private String createTask(String token, long assigneeId, String title) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", title);
        body.put("description", title);
        body.put("priority", "P2");
        body.put("assigneeId", Long.toString(assigneeId));
        body.put("dueDate", LocalDate.now().plusDays(3).toString());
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

    private String token(String email) throws Exception {
        var body = new LinkedHashMap<String, String>();
        body.put("tenantCode", seed.tenantCode);
        body.put("email", email);
        body.put("password", seed.password);
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private record OutboxEvent(long id, String eventType, String payload, Timestamp createdAt) {
    }
}
