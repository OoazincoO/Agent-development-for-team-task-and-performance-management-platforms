package com.teamtask.app;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.common.audit.AuditSink;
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
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.MvcResult;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccessControlTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private AuditSink audit;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private DirectorySeed seed;
    private DirectorySeed other;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "scope");
        other = DirectorySeed.create(provisioner, "other");
    }

    @Test
    void dataScopeFiltersUsersAndDepartments() throws Exception {
        String engineer = token(seed, seed.engineerEmail, null);
        String leader = token(seed, seed.leaderEmail, null);
        String admin = token(seed, seed.adminEmail, seed.adminOtp());

        mockMvc.perform(get("/api/v1/users").header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(seed.engineerId)));
        mockMvc.perform(get("/api/v1/users").header("Authorization", "Bearer " + leader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3));
        mockMvc.perform(get("/api/v1/users").header("Authorization", "Bearer " + admin))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(4));

        mockMvc.perform(get("/api/v1/depts").header("Authorization", "Bearer " + engineer))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1))
                .andExpect(jsonPath("$.items[0].id").value(Long.toString(seed.engineeringDeptId)));
        mockMvc.perform(get("/api/v1/depts").header("Authorization", "Bearer " + leader))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(1));
        mockMvc.perform(get("/api/v1/users/" + other.engineerId).header("Authorization", "Bearer " + admin))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void hiddenResourceIs404AndVisibleButForbiddenIs403() throws Exception {
        DirectorySeed mutable = DirectorySeed.create(provisioner, "deny");
        String engineer = token(mutable, mutable.engineerEmail, null);
        String leader = token(mutable, mutable.leaderEmail, null);
        String victimEmail = "victim@" + mutable.tenantCode + ".example";
        AccountProvisioner.CreatedUser victim = provisioner.createUser(
                mutable.tenantId, mutable.engineeringDeptId, victimEmail,
                "待停用", mutable.password, Roles.EMPLOYEE, false);
        String victimToken = token(mutable, victimEmail, null);

        mockMvc.perform(post("/api/v1/users/" + mutable.salesId + "/disable")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "engineer-hide-sales"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        mockMvc.perform(post("/api/v1/users/" + mutable.engineerId + "/disable")
                        .header("Authorization", "Bearer " + engineer)
                        .header("Idempotency-Key", "engineer-self-disable"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(post("/api/v1/users/" + mutable.adminId + "/disable")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "leader-hide-admin"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(get("/api/v1/users/" + mutable.salesId).header("Authorization", "Bearer " + leader))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/users/" + mutable.engineerId + "/disable")
                        .header("Authorization", "Bearer " + leader)
                        .header("Idempotency-Key", "leader-cannot-disable"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        String admin = token(mutable, mutable.adminEmail, mutable.adminOtp());
        MvcResult first = mockMvc.perform(post("/api/v1/users/" + victim.id() + "/disable")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", "admin-disable-victim"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andReturn();
        mockMvc.perform(post("/api/v1/users/" + victim.id() + "/disable")
                        .header("Authorization", "Bearer " + admin)
                        .header("Idempotency-Key", "admin-disable-victim"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISABLED"))
                .andExpect(header -> assertThat(header.getResponse().getHeader("X-Idempotent-Replay")).isEqualTo("true"));
        assertThat(first.getResponse().getContentAsString())
                .isEqualTo(mockMvc.perform(post("/api/v1/users/" + victim.id() + "/disable")
                                .header("Authorization", "Bearer " + admin)
                                .header("Idempotency-Key", "admin-disable-victim"))
                        .andReturn().getResponse().getContentAsString());

        mockMvc.perform(get("/api/v1/users/" + victim.id()).header("Authorization", "Bearer " + victimToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        TenantContext.set(mutable.tenantId);
        try {
            Integer denied = transactionTemplate.execute(status -> jdbc.queryForObject(
                    "SELECT count(*)::int FROM audit.audit_log WHERE tenant_id = ? AND result = 'DENIED'",
                    Integer.class, mutable.tenantId));
            Integer confirmedDenials = transactionTemplate.execute(status -> jdbc.queryForObject(
                    """
                    SELECT count(*)::int FROM audit.audit_log
                    WHERE tenant_id = ? AND result = 'DENIED' AND confirmed_by IS NOT NULL
                    """,
                    Integer.class, mutable.tenantId));
            assertThat(denied).isGreaterThanOrEqualTo(2);
            assertThat(confirmedDenials).isZero();
            audit.recordInNewTransaction(new com.teamtask.common.audit.AuditRecord(
                    mutable.tenantId, mutable.adminId, "CONFIRMED_SAMPLE", "user",
                    Long.toString(mutable.adminId), "SUCCESS", "ALL", java.util.Map.of(), mutable.adminId));
            Long stored = transactionTemplate.execute(status -> jdbc.queryForObject(
                    """
                    SELECT confirmed_by FROM audit.audit_log
                    WHERE tenant_id = ? AND action = 'CONFIRMED_SAMPLE'
                    """,
                    Long.class, mutable.tenantId));
            assertThat(stored).isEqualTo(mutable.adminId);
        } finally {
            TenantContext.clear();
        }
    }

    private String token(DirectorySeed directory, String email, String otp) throws Exception {
        var body = new java.util.LinkedHashMap<String, String>();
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
