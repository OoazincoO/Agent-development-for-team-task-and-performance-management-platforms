package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AiCollabApiTest extends AbstractIntegrationTest {

    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");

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

    private DirectorySeed seed;
    private DirectorySeed other;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "aicollab");
        other = DirectorySeed.create(provisioner, "aicx");
    }

    @Test
    void dayActivityUsesReportReadAndShanghaiDefaultDate() throws Exception {
        String access = accessToken(seed, seed.engineerEmail);
        String taskId = createTask(access, seed.engineerId, "当日活动任务");
        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/actions/start")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "start-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isOk());

        LocalDate today = LocalDate.now(SHANGHAI);
        mockMvc.perform(get("/api/v1/me/day-activity").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value(today.toString()))
                .andExpect(jsonPath("$.activities").isArray())
                .andExpect(jsonPath("$.openTasks").isArray())
                .andExpect(jsonPath("$.yesterdayPlan").isString())
                .andExpect(jsonPath("$.activities[?(@.taskRef=='T-" + taskId + "')]").exists());

        String reportRead = exchange(access, "report:read", "trace-day-report");
        mockMvc.perform(get("/api/v1/me/day-activity?date=" + today)
                        .header("Authorization", "Bearer " + reportRead))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.date").value(today.toString()));

        String taskRead = exchange(access, "task:read", "trace-day-task");
        mockMvc.perform(get("/api/v1/me/day-activity?date=" + today)
                        .header("Authorization", "Bearer " + taskRead))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        String sales = accessToken(seed, seed.salesEmail);
        JsonNode salesDay = read(mockMvc.perform(get("/api/v1/me/day-activity?date=" + today)
                        .header("Authorization", "Bearer " + sales))
                .andExpect(status().isOk())
                .andReturn());
        assertThat(salesDay.get("activities").toString()).doesNotContain("T-" + taskId);
        assertThat(salesDay.get("openTasks").toString()).doesNotContain("T-" + taskId);
    }

    @Test
    void batchCreateDraftAndUndoAreIdempotentAndScoped() throws Exception {
        String access = accessToken(seed, seed.engineerEmail);
        String parentId = createTask(access, seed.engineerId, "拆解父任务");
        String taskWrite = exchange(access, "task:write", "trace-split");
        String reportWrite = exchange(access, "report:write", "trace-draft");
        String reportRead = exchange(access, "report:read", "trace-read-write");
        long draftId = 7001L;
        String splitKey = "draft:" + draftId + ":v1";

        Map<String, Object> split = splitBody(draftId, "trace-split");
        MvcResult created = mockMvc.perform(post("/api/v1/tasks/" + parentId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", splitKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(split)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ids.length()").value(2))
                .andReturn();
        JsonNode first = read(created);
        mockMvc.perform(post("/api/v1/tasks/" + parentId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", splitKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(split)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Idempotent-Replay", "true"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .isEqualTo(created.getResponse().getContentAsString()));

        long childId = first.get("ids").get(0).asLong();
        TenantContext.set(seed.tenantId);
        try {
            String source = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT source FROM biz.task WHERE tenant_id = ? AND id = ?",
                    String.class, seed.tenantId, childId));
            Long storedDraft = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT ai_draft_id FROM biz.task WHERE tenant_id = ? AND id = ?",
                    Long.class, seed.tenantId, childId));
            String trace = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT ai_trace_id FROM biz.task WHERE tenant_id = ? AND id = ?",
                    String.class, seed.tenantId, childId));
            Integer audited = transactionTemplate.execute(status -> jdbc.queryForObject(
                    """
                    SELECT count(*)::int FROM audit.audit_log
                    WHERE tenant_id = ? AND agent_id = 'ai-assistant' AND resource_id = ?
                    """,
                    Integer.class, seed.tenantId, Long.toString(childId)));
            assertThat(source).isEqualTo("AI_SPLIT");
            assertThat(storedDraft).isEqualTo(draftId);
            assertThat(trace).isEqualTo("trace-split");
            assertThat(audited).isGreaterThanOrEqualTo(1);
        } finally {
            TenantContext.clear();
        }

        mockMvc.perform(post("/api/v1/tasks/" + parentId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + reportRead)
                        .header("Idempotency-Key", "draft:" + draftId + ":readonly")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(split)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        String outsider = accessToken(other, other.engineerEmail);
        mockMvc.perform(post("/api/v1/tasks/" + parentId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + outsider)
                        .header("Idempotency-Key", "cross-tenant-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(split)))
                .andExpect(status().isNotFound());

        String sales = accessToken(seed, seed.salesEmail);
        mockMvc.perform(post("/api/v1/tasks/" + parentId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + sales)
                        .header("Idempotency-Key", "hidden-parent-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(split)))
                .andExpect(status().isNotFound());

        LocalDate day = LocalDate.now(SHANGHAI);
        Map<String, Object> draft = new LinkedHashMap<>();
        draft.put("source", "AI_DRAFT");
        draft.put("aiDraftId", 8001);
        draft.put("aiTraceId", "trace-draft");
        draft.put("content", Map.of(
                "done", List.of(Map.of("text", "推进拆解", "refs", List.of("A1"))),
                "inProgress", List.of(),
                "blockers", List.of(),
                "planTomorrow", List.of(Map.of("text", "继续联调", "suggested", true)),
                "hours", List.of(Map.of("taskRef", "T-" + parentId, "value", 2, "needsConfirm", false)),
                "summary", "今天完成了拆解确认。"));
        String draftKey = "draft:8001:v1";
        MvcResult saved = mockMvc.perform(put("/api/v1/reports/" + day + "/draft")
                        .header("Authorization", "Bearer " + reportWrite)
                        .header("Idempotency-Key", draftKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.source").value("AI_DRAFT"))
                .andReturn();
        mockMvc.perform(put("/api/v1/reports/" + day + "/draft")
                        .header("Authorization", "Bearer " + reportWrite)
                        .header("Idempotency-Key", draftKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Idempotent-Replay", "true"))
                .andExpect(result -> assertThat(result.getResponse().getContentAsString())
                        .isEqualTo(saved.getResponse().getContentAsString()));
        mockMvc.perform(put("/api/v1/reports/" + day + "/draft")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", "draft:8001:wrong-scope")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        String reportId = read(saved).get("id").asText();
        mockMvc.perform(post("/api/v1/reports/" + reportId + "/submit")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "submit-" + reportId))
                .andExpect(status().isOk());
        mockMvc.perform(put("/api/v1/reports/" + day + "/draft")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:8001:after-submit")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(draft)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"));

        String undoKey = "draft:" + draftId + ":undo";
        Map<String, Object> close = Map.of(
                "ids", List.of(first.get("ids").get(0).asLong(), first.get("ids").get(1).asLong()),
                "close_reason", "CANCELLED",
                "aiTraceId", "trace-split");
        mockMvc.perform(post("/api/v1/tasks:batch-close")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", undoKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(close)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ids.length()").value(2));
        mockMvc.perform(post("/api/v1/tasks:batch-close")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", undoKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(close)))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Idempotent-Replay", "true"));
        mockMvc.perform(get("/api/v1/tasks/" + childId).header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"))
                .andExpect(jsonPath("$.closeReason").value("CANCELLED"));
    }

    @Test
    void dailyDraftPersistsEveryWorkDescriptionAndConfirmedHours() throws Exception {
        String access = accessToken(seed, seed.engineerEmail);
        String firstTask = createTask(access, seed.engineerId, "日报任务甲");
        String secondTask = createTask(access, seed.engineerId, "日报任务乙");
        LocalDate multiHoursDay = LocalDate.now(SHANGHAI).minusDays(3);
        Map<String, Object> multiHours = dailyDraftBody(8101, Map.of(
                "done", List.of(
                        Map.of("text", "完成接口设计", "refs", List.of("A1")),
                        Map.of("text", "完成权限校验", "refs", List.of("A2"))),
                "inProgress", List.of(Map.of("text", "继续补自动化测试", "refs", List.of("A3"))),
                "blockers", List.of(),
                "planTomorrow", List.of(Map.of("text", "提交验收", "suggested", true)),
                "hours", List.of(
                        Map.of("taskRef", "T-" + firstTask, "value", 2, "needsConfirm", false),
                        Map.of("taskRef", "T-" + secondTask, "value", 1.5, "needsConfirm", false)),
                "summary", "今天完成了两项并继续测试。"));
        JsonNode savedHours = read(mockMvc.perform(put("/api/v1/reports/" + multiHoursDay + "/draft")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:8101:v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(multiHours)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.hoursTotal").value(3.5))
                .andReturn());
        assertWorkTexts(savedHours, List.of("完成接口设计", "完成权限校验", "继续补自动化测试"));
        assertThat(itemHours(savedHours)).containsExactlyInAnyOrder(new BigDecimal("2.0"), new BigDecimal("1.5"));
        assertThat(itemTaskIds(savedHours)).containsExactlyInAnyOrder(firstTask, secondTask);

        LocalDate emptyHoursDay = LocalDate.now(SHANGHAI).minusDays(4);
        Map<String, Object> emptyHours = dailyDraftBody(8102, Map.of(
                "done", List.of(
                        Map.of("text", "完成导出范围确认", "refs", List.of("A1")),
                        Map.of("text", "完成样例文件核对", "refs", List.of("A2"))),
                "inProgress", List.of(Map.of("text", "继续整理导出边界", "refs", List.of("A3"))),
                "blockers", List.of(),
                "planTomorrow", List.of(Map.of("text", "继续联调", "suggested", true)),
                "hours", List.of(),
                "summary", "当天没有登记工时。"));
        JsonNode savedEmpty = read(mockMvc.perform(put("/api/v1/reports/" + emptyHoursDay + "/draft")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:8102:v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(emptyHours)))
                .andExpect(status().isOk())
                .andReturn());
        assertWorkTexts(savedEmpty, List.of("完成导出范围确认", "完成样例文件核对", "继续整理导出边界"));
        assertThat(savedEmpty.get("items")).hasSize(3);

        LocalDate oneHourDay = LocalDate.now(SHANGHAI).minusDays(5);
        Map<String, Object> oneHour = dailyDraftBody(8103, Map.of(
                "done", List.of(Map.of("text", "推进日报导出并提交验收", "refs", List.of("A1"))),
                "inProgress", List.of(Map.of("text", "继续整理导出边界", "refs", List.of("A1"))),
                "blockers", List.of(),
                "planTomorrow", List.of(Map.of("text", "完成导出联调", "taskRef", "T-" + firstTask, "suggested", true)),
                "hours", List.of(Map.of("taskRef", "T-" + firstTask, "value", 3, "needsConfirm", false)),
                "summary", "今天推进了日报导出。"));
        JsonNode savedOne = read(mockMvc.perform(put("/api/v1/reports/" + oneHourDay + "/draft")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:8103:v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(oneHour)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hoursTotal").value(3.0))
                .andReturn());
        assertWorkTexts(savedOne, List.of("推进日报导出并提交验收", "继续整理导出边界"));
        assertThat(itemTaskIds(savedOne)).containsExactly(firstTask);

        Map<String, Object> explicit = new LinkedHashMap<>();
        explicit.put("source", "AI_DRAFT");
        explicit.put("aiDraftId", 8104);
        explicit.put("problems", "");
        explicit.put("tomorrowPlan", "手写条目");
        explicit.put("items", List.of(Map.of("content", "手工条目内容", "hours", 1.0, "taskId", firstTask)));
        mockMvc.perform(put("/api/v1/reports/" + LocalDate.now(SHANGHAI).minusDays(6) + "/draft")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:8104:v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(explicit)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].content").value("手工条目内容"))
                .andExpect(jsonPath("$.hoursTotal").value(1.0));
    }

    @Test
    void modifiedOrFinishedTasksCannotBeUndoneAtomically() throws Exception {
        String access = accessToken(seed, seed.engineerEmail);
        String parentId = createTask(access, seed.engineerId, "撤销校验父任务");
        JsonNode created = read(mockMvc.perform(post("/api/v1/tasks/" + parentId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:9001:v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(splitBody(9001L, "trace-undo"))))
                .andExpect(status().isOk())
                .andReturn());
        String first = created.get("ids").get(0).asText();
        String second = created.get("ids").get(1).asText();

        mockMvc.perform(patch("/api/v1/tasks/" + first)
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "patch-" + first)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "title", "已被修改的子任务",
                                "assigneeId", Long.toString(seed.engineerId),
                                "dueDate", LocalDate.now().plusDays(3).toString(),
                                "version", 0))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/tasks:batch-close")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:9001:undo")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ids", List.of(Long.parseLong(first), Long.parseLong(second)),
                                "close_reason", "CANCELLED"))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("任务已被他人修改"));
        mockMvc.perform(get("/api/v1/tasks/" + second).header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("TODO"));

        mockMvc.perform(post("/api/v1/tasks/" + second + "/actions/start")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "start-" + second)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":0}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/tasks/" + second + "/actions/submit")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "submit-" + second)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1}"))
                .andExpect(status().isOk());
        String leader = accessToken(seed, seed.leaderEmail);
        mockMvc.perform(post("/api/v1/tasks/" + second + "/actions/accept")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "accept-" + second)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":2}"))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/tasks:batch-close")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:9001:undo-done")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ids", List.of(Long.parseLong(second)),
                                "close_reason", "CANCELLED"))))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/tasks:batch-close")
                        .header("Authorization", "Bearer " + access)
                        .header("Idempotency-Key", "draft:9001:undo-missing")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "ids", List.of(1L),
                                "close_reason", "CANCELLED"))))
                .andExpect(status().isNotFound());
    }

    private Map<String, Object> dailyDraftBody(long draftId, Map<String, Object> content) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("source", "AI_DRAFT");
        body.put("aiDraftId", draftId);
        body.put("aiTraceId", "trace-draft-" + draftId);
        body.put("content", content);
        return body;
    }

    private static void assertWorkTexts(JsonNode report, List<String> expected) {
        String joined = report.get("items").toString();
        for (String text : expected) {
            assertThat(joined).contains(text);
            int first = joined.indexOf(text);
            assertThat(joined.indexOf(text, first + text.length())).isEqualTo(-1);
        }
    }

    private static List<BigDecimal> itemHours(JsonNode report) {
        List<BigDecimal> hours = new ArrayList<>();
        report.get("items").forEach(item -> hours.add(item.get("hours").decimalValue()));
        return hours;
    }

    private static List<String> itemTaskIds(JsonNode report) {
        List<String> ids = new ArrayList<>();
        report.get("items").forEach(item -> {
            if (item.hasNonNull("taskId")) {
                ids.add(item.get("taskId").asText());
            }
        });
        return ids;
    }

    private Map<String, Object> splitBody(long draftId, String traceId) {
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("index", 0);
        first.put("title", "澄清范围");
        first.put("description", "确认筛选条件");
        first.put("estimateHours", 2);
        first.put("priority", "P2");
        first.put("dependsOn", List.of());
        first.put("acceptance", "范围明确");
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("index", 1);
        second.put("title", "完成实现");
        second.put("description", "按范围实现");
        second.put("estimateHours", 4);
        second.put("priority", "P2");
        second.put("dependsOn", List.of(0));
        second.put("acceptance", "可以验收");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("source", "AI_SPLIT");
        body.put("aiTraceId", traceId);
        body.put("draftId", draftId);
        body.put("subtasks", List.of(first, second));
        return body;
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

    private String exchange(String subject, String scope, String traceId) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
        body.put("subject_token", subject);
        body.put("subject_token_type", "urn:ietf:params:oauth:token-type:access_token");
        body.put("requested_token_type", "urn:ietf:params:oauth:token-type:access_token");
        body.put("actor", "ai-assistant");
        body.put("scope", scope);
        body.put("trace_id", traceId);
        body.put("reexchangeable", false);
        MvcResult result = mockMvc.perform(post("/api/v1/auth/token-exchange")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("access_token").asText();
    }

    private String accessToken(DirectorySeed directory, String email) throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", directory.tenantCode,
                                "email", email,
                                "password", directory.password,
                                "otp", ""))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private JsonNode read(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString());
    }
}
