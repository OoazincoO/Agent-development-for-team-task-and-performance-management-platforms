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

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TaskDataScopeTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;

    private DirectorySeed seed;
    private final Map<String, String> tokens = new ConcurrentHashMap<>();

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "scopeleak");
    }

    @Test
    void detailHidesOutOfScopeParentTitle() throws Exception {
        String admin = token(seed.adminEmail, seed.adminOtp());
        String engineer = token(seed.engineerEmail, null);
        String parentId = createTask(admin, seed.salesId, "范围外父任务标题", null);
        String childId = createTask(admin, seed.engineerId, "范围内子任务", parentId);

        mockMvc.perform(get("/api/v1/tasks/" + parentId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/tasks/" + childId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(childId))
                .andExpect(jsonPath("$.parentId").value(parentId))
                .andExpect(jsonPath("$.parentTitle").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.title").value("范围内子任务"));
        mockMvc.perform(get("/api/v1/tasks/" + childId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parentTitle").value("范围外父任务标题"));
    }

    @Test
    void detailAndListCountOnlyVisibleChildren() throws Exception {
        String admin = token(seed.adminEmail, seed.adminOtp());
        String engineer = token(seed.engineerEmail, null);
        String leader = token(seed.leaderEmail, null);
        String parentId = createTask(admin, seed.engineerId, "进度父任务", null);
        String visibleChildId = createTask(admin, seed.engineerId, "可见子任务", parentId);
        String hiddenDoneId = createTask(admin, seed.salesId, "范围外已完成子任务", parentId);
        createTask(admin, seed.salesId, "范围外未完成子任务", parentId);
        completeTask(engineer, leader, visibleChildId);
        completeTask(token(seed.salesEmail, null), admin, hiddenDoneId);

        mockMvc.perform(get("/api/v1/tasks/" + parentId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.childProgress.done").value(1))
                .andExpect(jsonPath("$.childProgress.total").value(1));
        JsonNode listed = findListed(engineer, parentId);
        assertThat(listed.get("childProgress").get("done").asInt()).isEqualTo(1);
        assertThat(listed.get("childProgress").get("total").asInt()).isEqualTo(1);

        mockMvc.perform(get("/api/v1/tasks/" + parentId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.childProgress.done").value(2))
                .andExpect(jsonPath("$.childProgress.total").value(3));
    }

    @Test
    void listDoesNotFallBackToOutOfScopeChildrenWhenNoneAreVisible() throws Exception {
        String admin = token(seed.adminEmail, seed.adminOtp());
        String engineer = token(seed.engineerEmail, null);
        String parentId = createTask(admin, seed.engineerId, "仅含范围外子任务的父任务", null);
        String hiddenChildId = createTask(admin, seed.salesId, "唯一的范围外子任务", parentId);
        completeTask(token(seed.salesEmail, null), admin, hiddenChildId);

        mockMvc.perform(get("/api/v1/tasks/" + parentId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.childProgress").value(org.hamcrest.Matchers.nullValue()));
        JsonNode listed = findListed(engineer, parentId);
        assertThat(listed.get("childProgress").isNull()).isTrue();
        mockMvc.perform(get("/api/v1/tasks/" + parentId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.childProgress.done").value(1))
                .andExpect(jsonPath("$.childProgress.total").value(1));
    }

    @Test
    void blockedOutOfScopeDependencyMatchesMissingDependency() throws Exception {
        String admin = token(seed.adminEmail, seed.adminOtp());
        String engineer = token(seed.engineerEmail, null);
        String taskId = createTask(engineer, seed.engineerId, "待阻塞任务", null);
        String hiddenDepId = createTask(admin, seed.salesId, "范围外依赖任务", null);
        String missingDepId = "1";

        mockMvc.perform(get("/api/v1/tasks/" + hiddenDepId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isNotFound());

        JsonNode hidden = read(block(engineer, taskId, hiddenDepId)
                .andExpect(status().isUnprocessableEntity())
                .andReturn());
        JsonNode missing = read(block(engineer, taskId, missingDepId)
                .andExpect(status().isUnprocessableEntity())
                .andReturn());
        assertThat(hidden.get("code").asText()).isEqualTo(missing.get("code").asText());
        assertThat(hidden.get("message").asText()).isEqualTo(missing.get("message").asText());
        assertThat(hidden.get("message").asText()).isEqualTo("依赖项不合法");
        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.blocked").value(false));
    }

    private JsonNode findListed(String token, String taskId) throws Exception {
        MvcResult result = mockMvc.perform(get("/api/v1/tasks?page=1&size=100")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode items = objectMapper.readTree(result.getResponse().getContentAsString()).get("items");
        for (JsonNode item : items) {
            if (taskId.equals(item.get("id").asText())) {
                return item;
            }
        }
        throw new AssertionError("任务未出现在列表中: " + taskId);
    }

    private void completeTask(String assigneeToken, String acceptorToken, String taskId) throws Exception {
        transit(assigneeToken, taskId, "start", 0).andExpect(status().isOk());
        transit(assigneeToken, taskId, "submit", 1).andExpect(status().isOk());
        transit(acceptorToken, taskId, "accept", 2).andExpect(status().isOk());
    }

    private org.springframework.test.web.servlet.ResultActions transit(
            String token, String taskId, String action, int version) throws Exception {
        return mockMvc.perform(post("/api/v1/tasks/" + taskId + "/actions/" + action)
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", action + "-" + taskId + "-" + version + "-" + UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"version\":" + version + "}"));
    }

    private org.springframework.test.web.servlet.ResultActions block(String token, String taskId, String dependencyId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("version", 0);
        body.put("blocked", true);
        body.put("reason", "等待依赖");
        body.put("dependencyTaskIds", List.of(dependencyId));
        return mockMvc.perform(post("/api/v1/tasks/" + taskId + "/blocked")
                .header("Authorization", "Bearer " + token)
                .header("Idempotency-Key", "block-" + taskId + "-" + dependencyId + "-" + UUID.randomUUID())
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

    private String token(String email, String otp) throws Exception {
        String cached = tokens.get(email);
        if (cached != null) {
            return cached;
        }
        var body = new LinkedHashMap<String, String>();
        body.put("tenantCode", seed.tenantCode);
        body.put("email", email);
        body.put("password", seed.password);
        if (otp != null) {
            body.put("otp", otp);
        }
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        String access = objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
        tokens.put(email, access);
        return access;
    }
}
