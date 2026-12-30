package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.auth.DelegationKeyMaterial;
import com.teamtask.auth.JwtService;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.Roles;
import com.teamtask.common.tenant.TenantContext;
import com.teamtask.user.AccountProvisioner;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class TokenExchangeApiTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;
    @Autowired
    private JwtService jwt;
    @Autowired
    private DelegationKeyMaterial delegationKeys;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private DirectorySeed seed;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "obo");
    }

    @Test
    void readScopesIssueFiveMinuteDelegationToken() throws Exception {
        String access = accessToken(seed.engineerEmail);
        MvcResult result = exchange(access, "task:read", "trace-read-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(300))
                .andExpect(jsonPath("$.reexchangeable").value(false))
                .andExpect(jsonPath("$.token_type").value("Bearer"))
                .andExpect(jsonPath("$.scope").value("task:read"))
                .andReturn();
        String token = objectMapper.readTree(result.getResponse().getContentAsString()).get("access_token").asText();
        assertThat(token).isNotEqualTo(access);
        Claims claims = parseDelegation(token);
        assertThat(headerAlg(token)).isEqualTo("RS256");
        assertThat(claims.getSubject()).isEqualTo(Long.toString(seed.engineerId));
        assertThat(claims.get("act", String.class)).isEqualTo("ai-assistant");
        assertThat(claims.get("trace_id", String.class)).isEqualTo("trace-read-1");
        assertThat(claims.get("tenant_id", String.class)).isEqualTo(Long.toString(seed.tenantId));
        assertThat(claims.get("tid", String.class)).isEqualTo(Long.toString(seed.tenantId));
        assertThat(claims.get("scope", String.class)).isEqualTo("task:read");
        assertThat(claims.get("scope_ver", Integer.class)).isEqualTo(1);
        assertThat(claims.get("data_scope", String.class)).isEqualTo("SELF");
        assertThat(claims.getId()).isNotBlank();
        assertThat(claims.getExpiration().toInstant().getEpochSecond() - claims.getIssuedAt().toInstant().getEpochSecond())
                .isEqualTo(300);
        assertThat(claims.get("roles")).asList().contains("EMPLOYEE");

        exchange(access, "task:read report:read", "trace-read-2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(300))
                .andExpect(jsonPath("$.scope").value("task:read report:read"));
        exchange(access, "report:read", "trace-read-3")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(300));

        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN_SCOPE"));

        TenantContext.set(seed.tenantId);
        try {
            Integer audited = transactionTemplate.execute(status -> jdbc.queryForObject(
                    """
                    SELECT count(*)::int FROM audit.audit_log
                    WHERE tenant_id = ? AND action = 'TOKEN_EXCHANGE' AND result = 'SUCCESS'
                    """,
                    Integer.class, seed.tenantId));
            assertThat(audited).isGreaterThanOrEqualTo(1);
        } finally {
            TenantContext.clear();
        }
    }

    @Test
    void writeScopesIssueSixtySecondTokenAndRejectMixOrUnknown() throws Exception {
        String access = accessToken(seed.engineerEmail);
        MvcResult write = exchange(access, "task:write", "trace-write-1")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(60))
                .andExpect(jsonPath("$.reexchangeable").value(false))
                .andReturn();
        String token = objectMapper.readTree(write.getResponse().getContentAsString()).get("access_token").asText();
        Claims claims = parseDelegation(token);
        assertThat(claims.get("scope", String.class)).isEqualTo("task:write");
        assertThat(claims.getExpiration().toInstant().getEpochSecond() - claims.getIssuedAt().toInstant().getEpochSecond())
                .isEqualTo(60);

        exchange(access, "report:write", "trace-write-2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.expires_in").value(60));
        exchange(access, "task:write report:write", "trace-write-mix")
                .andExpect(status().isForbidden());
        exchange(access, "task:read task:write", "trace-mixed")
                .andExpect(status().isForbidden());
        exchange(access, "task:admin", "trace-unknown")
                .andExpect(status().isForbidden());
        exchange(access, "task:read unknown:scope", "trace-unknown-2")
                .andExpect(status().isForbidden());
    }

    @Test
    void rejectsSecondExchangeAndInvalidSubjectTokens() throws Exception {
        String access = accessToken(seed.engineerEmail);
        String delegated = objectMapper.readTree(exchange(access, "task:read", "trace-first")
                        .andExpect(status().isOk())
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("access_token")
                .asText();
        exchange(delegated, "task:write", "trace-second")
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));

        exchange("not-a-jwt", "task:read", "trace-bad")
                .andExpect(status().isUnauthorized());

        ActiveAccount account = engineerAccount();
        String expired = jwt.issue(
                account,
                UUID.randomUUID().toString(),
                Instant.now().minus(Duration.ofHours(1)),
                Instant.now().minus(Duration.ofMinutes(5)));
        exchange(expired, "task:read", "trace-expired")
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsRevokedDisabledAndStaleAccessTokens() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(seed.leaderEmail)))
                .andExpect(status().isOk())
                .andReturn();
        String access = objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
        String refresh = login.getResponse().getCookie("refresh_token").getValue();
        String csrf = login.getResponse().getCookie("csrf_token").getValue();
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + access)
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", refresh),
                                new jakarta.servlet.http.Cookie("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        exchange(access, "task:read", "trace-revoked")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        AccountProvisioner.CreatedUser victim = provisioner.createUser(
                seed.tenantId, seed.engineeringDeptId, "stale@" + seed.tenantCode + ".example",
                "失效", seed.password, Roles.EMPLOYEE, false);
        String victimToken = accessToken("stale@" + seed.tenantCode + ".example");
        TenantContext.set(seed.tenantId);
        try {
            transactionTemplate.executeWithoutResult(status -> jdbc.update(
                    "UPDATE biz.sys_user SET status = 2, scope_ver = scope_ver + 1 WHERE tenant_id = ? AND id = ?",
                    seed.tenantId, victim.id()));
        } finally {
            TenantContext.clear();
        }
        exchange(victimToken, "task:read", "trace-disabled")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));

        AccountProvisioner.CreatedUser moved = provisioner.createUser(
                seed.tenantId, seed.engineeringDeptId, "moved@" + seed.tenantCode + ".example",
                "调岗", seed.password, Roles.EMPLOYEE, false);
        String movedToken = accessToken("moved@" + seed.tenantCode + ".example");
        TenantContext.set(seed.tenantId);
        try {
            transactionTemplate.executeWithoutResult(status -> jdbc.update(
                    "UPDATE biz.sys_user SET dept_id = ?, scope_ver = scope_ver + 1 WHERE tenant_id = ? AND id = ?",
                    seed.salesDeptId, seed.tenantId, moved.id()));
        } finally {
            TenantContext.clear();
        }
        exchange(movedToken, "report:read", "trace-moved")
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));
    }

    @Test
    void rejectsRegexAlgBypassOnAccessTokenUsedAsSubject() throws Exception {
        String header = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"alg\":\"none\",\"note\":\"\\\"alg\\\":\\\"RS256\\\"\"}".getBytes(StandardCharsets.UTF_8));
        String payload = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("{\"sub\":\"1\"}".getBytes(StandardCharsets.UTF_8));
        exchange(header + "." + payload + ".c2ln", "task:read", "trace-alg")
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + header + "." + payload + ".c2ln"))
                .andExpect(status().isUnauthorized());
    }

    private org.springframework.test.web.servlet.ResultActions exchange(String subject, String scope, String traceId)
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

    private Claims parseDelegation(String token) {
        return Jwts.parser()
                .verifyWith(delegationKeys.keys().publicKey())
                .requireIssuer("teamtask")
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    private String headerAlg(String token) throws Exception {
        JsonNode header = objectMapper.readTree(Base64.getUrlDecoder().decode(token.split("\\.")[0]));
        return header.get("alg").asText();
    }

    private String accessToken(String email) throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private String loginJson(String email) throws Exception {
        return objectMapper.writeValueAsString(Map.of(
                "tenantCode", seed.tenantCode,
                "email", email,
                "password", seed.password,
                "otp", ""));
    }

    private ActiveAccount engineerAccount() {
        return new ActiveAccount(
                seed.engineerId, seed.tenantId, seed.engineeringDeptId, "工程师", 1, 1, false,
                Set.of(Roles.EMPLOYEE), Set.of(Permissions.USER_READ, Permissions.DEPT_READ));
    }
}
