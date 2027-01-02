package com.teamtask.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.auth.DelegationJwtService;
import com.teamtask.auth.RefreshTokenService;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.Roles;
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

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DelegationAccessApiTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;
    @Autowired
    private DelegationJwtService delegation;
    @Autowired
    private RefreshTokenService sessions;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private DirectorySeed seed;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "deleg");
    }

    @Test
    void readDelegationTokenCanCallMatchingTaskReadsAndUserTokenStillWorks() throws Exception {
        String access = accessToken(seed.engineerEmail);
        String taskId = createTask(access, seed.engineerId, "委托只读任务");
        String readToken = exchange(access, "task:read", "trace-read-ok");

        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + readToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(taskId));
        mockMvc.perform(get("/api/v1/tasks?status=TODO").header("Authorization", "Bearer " + readToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + taskId + "')]").exists());

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(Long.toString(seed.engineerId)));
        mockMvc.perform(get("/api/v1/tasks/board?dim=status").header("Authorization", "Bearer " + access))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + access))
                .andExpect(status().isOk());

        String sales = accessToken(seed.salesEmail);
        String hiddenId = createTask(sales, seed.salesId, "范围外任务");
        mockMvc.perform(get("/api/v1/tasks/" + hiddenId).header("Authorization", "Bearer " + readToken))
                .andExpect(status().isNotFound());

        TenantContext.set(seed.tenantId);
        try {
            Integer audited = transactionTemplate.execute(status -> jdbc.queryForObject(
                    """
                    SELECT count(*)::int FROM audit.audit_log
                    WHERE tenant_id = ? AND agent_id = 'ai-assistant' AND resource_id = ?
                    """,
                    Integer.class, seed.tenantId, hiddenId));
            assertThat(audited).isGreaterThanOrEqualTo(1);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void mismatchedScopeAndNonContractEndpointsAreRejected() throws Exception {
        String access = accessToken(seed.engineerEmail);
        String taskId = createTask(access, seed.engineerId, "scope 校验任务");
        String readToken = exchange(access, "task:read", "trace-read-deny");
        String reportRead = exchange(access, "report:read", "trace-report-read");
        String taskWrite = exchange(access, "task:write", "trace-task-write");
        String reportWrite = exchange(access, "report:write", "trace-report-write");

        mockMvc.perform(post("/api/v1/tasks")
                        .header("Authorization", "Bearer " + readToken)
                        .header("Idempotency-Key", "deleg-read-cannot-write")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + taskWrite))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(get("/api/v1/reports").header("Authorization", "Bearer " + readToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(get("/api/v1/tasks/" + taskId).header("Authorization", "Bearer " + reportRead))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + readToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(get("/api/v1/users/" + seed.engineerId).header("Authorization", "Bearer " + readToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(get("/api/v1/tasks/board?dim=status").header("Authorization", "Bearer " + readToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(put("/api/v1/reports/" + LocalDate.now() + "/draft")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", "deleg-write-wrong-scope")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + reportWrite)
                        .header("Idempotency-Key", "deleg-report-write-task")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));
    }

    @Test
    void writeDelegationTokensAreAcceptedOnlyOnContractWritePaths() throws Exception {
        String access = accessToken(seed.engineerEmail);
        String taskId = createTask(access, seed.engineerId, "写令牌路径任务");
        String taskWrite = exchange(access, "task:write", "trace-write-path");
        String reportWrite = exchange(access, "report:write", "trace-report-write-path");

        mockMvc.perform(post("/api/v1/tasks/" + taskId + "/subtasks:batch")
                        .header("Authorization", "Bearer " + taskWrite)
                        .header("Idempotency-Key", "deleg-write-missing-api")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity());
        mockMvc.perform(put("/api/v1/reports/" + LocalDate.now() + "/draft")
                        .header("Authorization", "Bearer " + reportWrite)
                        .header("Idempotency-Key", "deleg-report-missing-api")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnprocessableEntity());
    }

    @Test
    void secondExchangeExpiredRevokedAndStaleDelegationTokensAreRejected() throws Exception {
        String access = accessToken(seed.engineerEmail);
        String readToken = exchange(access, "task:read", "trace-reuse");
        exchangeRaw(readToken, "task:write", "trace-second")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        ActiveAccount account = engineerAccount();
        String expired = delegation.issue(
                account,
                UUID.randomUUID().toString(),
                Instant.now().minus(Duration.ofMinutes(10)),
                Instant.now().minus(Duration.ofMinutes(5)),
                List.of("task:read"),
                "trace-expired-deleg");
        mockMvc.perform(get("/api/v1/tasks").header("Authorization", "Bearer " + expired))
                .andExpect(status().isUnauthorized());

        String revoked = exchange(access, "task:read", "trace-revoke-deleg");
        String jti = objectMapper.readTree(java.util.Base64.getUrlDecoder().decode(revoked.split("\\.")[1]))
                .get("jti").asText();
        sessions.revokeAccessToken(jti, Instant.now().plus(Duration.ofMinutes(5)));
        mockMvc.perform(get("/api/v1/tasks").header("Authorization", "Bearer " + revoked))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        AccountProvisioner.CreatedUser moved = provisioner.createUser(
                seed.tenantId, seed.engineeringDeptId, "deleg-moved@" + seed.tenantCode + ".example",
                "调岗", seed.password, Roles.EMPLOYEE, false);
        String movedAccess = accessToken("deleg-moved@" + seed.tenantCode + ".example");
        String movedDeleg = exchange(movedAccess, "task:read", "trace-moved-deleg");
        TenantContext.set(seed.tenantId);
        try {
            transactionTemplate.executeWithoutResult(status -> jdbc.update(
                    "UPDATE biz.sys_user SET dept_id = ?, scope_ver = scope_ver + 1 WHERE tenant_id = ? AND id = ?",
                    seed.salesDeptId, seed.tenantId, moved.id()));
        } finally {
            TenantContext.clear();
        }
        mockMvc.perform(get("/api/v1/tasks").header("Authorization", "Bearer " + movedDeleg))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));
    }

    private String exchange(String subject, String scope, String traceId) throws Exception {
        MvcResult result = exchangeRaw(subject, scope, traceId).andExpect(status().isOk()).andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("access_token").asText();
    }

    private org.springframework.test.web.servlet.ResultActions exchangeRaw(String subject, String scope, String traceId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("grant_type", "urn:ietf:params:oauth:grant-type:token-exchange");
        body.put("subject_token", subject);
        body.put("subject_token_type", "urn:ietf:params:oauth:token-type:access_token");
        body.put("requested_token_type", "urn:ietf:params:oauth:token-type:access_token");
        body.put("actor", "ai-assistant");
        body.put("scope", scope);
        body.put("trace_id", traceId);
        body.put("reexchangeable", false);
        return mockMvc.perform(post("/api/v1/auth/token-exchange")
                .contentType(MediaType.APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(body)));
    }

    private String createTask(String token, String title) throws Exception {
        return createTask(token, seed.engineerId, title);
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

    private String accessToken(String email) throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "tenantCode", seed.tenantCode,
                                "email", email,
                                "password", seed.password,
                                "otp", ""))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private ActiveAccount engineerAccount() {
        return new ActiveAccount(
                seed.engineerId, seed.tenantId, seed.engineeringDeptId, "工程师", 1, 1, false,
                Set.of(Roles.EMPLOYEE), Set.of(Permissions.TASK_READ, Permissions.TASK_WRITE, Permissions.REPORT_READ));
    }
}
