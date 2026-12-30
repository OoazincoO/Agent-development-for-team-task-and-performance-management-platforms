package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.app.outbox.OutboxRelay;
import com.teamtask.app.outbox.RabbitTopology;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.user.AccountProvisioner;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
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
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BizEventIngestionTest extends AbstractIntegrationTest {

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
        seed = DirectorySeed.create(provisioner, "ingest");
    }

    @Test
    void outboxRelayIsConsumedIntoBizEventIncludingDeadlineChanged() throws Exception {
        String engineer = token(seed.engineerEmail);
        String leader = token(seed.leaderEmail);
        String taskId = createTask(engineer, seed.engineerId, "消费落库任务");
        LocalDate newDue = LocalDate.now().plusDays(12);
        JsonNode requested = read(mockMvc.perform(post("/api/v1/tasks/" + taskId + "/due-changes")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "ingest-req-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "newDueDate", newDue.toString(),
                                "reasonType", "DELAY",
                                "reason", "普通延后"))))
                .andExpect(status().isOk())
                .andReturn());
        mockMvc.perform(post("/api/v1/due-changes/" + requested.get("id").asText() + "/approve")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "ingest-ok-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"approved\":true}"))
                .andExpect(status().isOk());

        OutboxRow created = loadOutbox(Long.parseLong(taskId), "task.created");
        OutboxRow deadline = loadOutbox(Long.parseLong(taskId), "task.deadline_changed");
        assertThat(relay.publishPending()).isGreaterThan(0);

        JsonNode createdProps = waitForEvent(created.id());
        assertThat(createdProps.get("event_type").asText()).isEqualTo("task.created");
        assertThat(createdProps.get("source").asText()).isEqualTo("OUTBOX");
        assertThat(createdProps.get("task_id").asLong()).isEqualTo(Long.parseLong(taskId));

        JsonNode deadlineRow = waitForEvent(deadline.id());
        assertThat(deadlineRow.get("event_type").asText()).isEqualTo("task.deadline_changed");
        JsonNode props = objectMapper.readTree(deadlineRow.get("props").asText());
        assertThat(props.get("reason_type").asText()).isEqualTo("DELAY");
        assertThat(props.get("resets_baseline").asBoolean()).isFalse();
        assertThat(props.get("new_due_date").asText()).isEqualTo(newDue.toString());
    }

    @Test
    void redeliveryDoesNotInsertDuplicateBizEvent() throws Exception {
        String engineer = token(seed.engineerEmail);
        String taskId = createTask(engineer, seed.engineerId, "重投幂等任务");
        OutboxRow created = loadOutbox(Long.parseLong(taskId), "task.created");
        assertThat(relay.publishPending()).isGreaterThan(0);
        waitForEvent(created.id());
        assertThat(countEvents(created.id())).isEqualTo(1);

        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(Long.toString(created.id()));
        properties.setHeader("tenant_id", Long.toString(seed.tenantId));
        properties.setHeader("message_id", Long.toString(created.id()));
        Message message = MessageBuilder.withBody(created.payload().getBytes(StandardCharsets.UTF_8))
                .andProperties(properties)
                .build();
        rabbit.send(RabbitTopology.EXCHANGE, "task.created", message);

        long deadline = System.currentTimeMillis() + 3000;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(200);
            assertThat(countEvents(created.id())).isEqualTo(1);
        }
    }

    private JsonNode waitForEvent(long eventId) throws Exception {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            JsonNode row = loadEvent(eventId);
            if (row != null) {
                return row;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("obs.biz_event 未写入 event_id=" + eventId);
    }

    private JsonNode loadEvent(long eventId) throws Exception {
        try (Connection connection = migrator();
             PreparedStatement query = connection.prepareStatement(
                     """
                     SELECT event_type, source, task_id, props::text AS props
                     FROM obs.biz_event
                     WHERE tenant_id = ? AND event_id = ?
                     """)) {
            query.setLong(1, seed.tenantId);
            query.setLong(2, eventId);
            try (ResultSet rs = query.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                var node = objectMapper.createObjectNode();
                node.put("event_type", rs.getString("event_type"));
                node.put("source", rs.getString("source"));
                node.put("task_id", rs.getLong("task_id"));
                node.put("props", rs.getString("props"));
                return node;
            }
        }
    }

    private int countEvents(long eventId) throws Exception {
        try (Connection connection = migrator();
             PreparedStatement query = connection.prepareStatement(
                     "SELECT count(*) FROM obs.biz_event WHERE tenant_id = ? AND event_id = ?")) {
            query.setLong(1, seed.tenantId);
            query.setLong(2, eventId);
            try (ResultSet rs = query.executeQuery()) {
                assertThat(rs.next()).isTrue();
                return rs.getInt(1);
            }
        }
    }

    private OutboxRow loadOutbox(long taskId, String eventType) {
        TenantContext.set(seed.tenantId);
        try {
            return transactionTemplate.execute(status -> jdbc.query(
                    """
                    SELECT id, event_type, payload::text, created_at
                    FROM biz.outbox_event
                    WHERE tenant_id = ? AND aggregate_id = ? AND event_type = ?
                    ORDER BY created_at, id
                    """,
                    rs -> {
                        assertThat(rs.next()).isTrue();
                        return new OutboxRow(rs.getLong("id"), rs.getString("payload"));
                    },
                    seed.tenantId, taskId, eventType));
        } finally {
            TenantContext.clear();
        }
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

    private static Connection migrator() throws Exception {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    private record OutboxRow(long id, String payload) {
    }
}
