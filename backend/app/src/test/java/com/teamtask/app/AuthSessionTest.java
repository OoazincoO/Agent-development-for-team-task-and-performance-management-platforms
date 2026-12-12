package com.teamtask.app;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.auth.JwtKeyMaterial;
import com.teamtask.auth.JwtService;
import com.teamtask.common.security.ActiveAccount;
import com.teamtask.common.security.Permissions;
import com.teamtask.common.security.Roles;
import com.teamtask.user.AccountProvisioner;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Set;
import java.util.UUID;

import com.teamtask.common.tenant.TenantContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AuthSessionTest extends AbstractIntegrationTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private AccountProvisioner provisioner;
    @Autowired
    private StringRedisTemplate redis;
    @Autowired
    private JwtService jwt;
    @Autowired
    private JwtKeyMaterial keys;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transactionTemplate;

    private DirectorySeed seed;

    @BeforeAll
    void seed() {
        seed = DirectorySeed.create(provisioner, "auth");
    }

    @Test
    void loginRefreshAndReuseRevokesTheFamily() throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(seed.engineerEmail, null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.expiresIn").value(900))
                .andExpect(jsonPath("$.user.id").value(Long.toString(seed.engineerId)))
                .andReturn();
        String access = objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
        assertThat(login.getResponse().getContentAsString()).doesNotContain("refresh");
        assertRs256Lifetime(access);
        String refresh = cookie(login, "refresh_token");
        String csrf = cookie(login, "csrf_token");
        assertThat(header(login, "refresh_token"))
                .contains("HttpOnly")
                .contains("SameSite=Strict")
                .contains("Path=/api/v1/auth");
        String csrfHeader = header(login, "csrf_token");
        assertThat(csrfHeader).doesNotContain("HttpOnly").contains("SameSite=Strict").contains("Path=/");
        assertThat(csrfHeader).doesNotContain("Path=/api");

        MvcResult rotated = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", refresh),
                                new jakarta.servlet.http.Cookie("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").exists())
                .andReturn();
        String newRefresh = cookie(rotated, "refresh_token");
        String newCsrf = cookie(rotated, "csrf_token");
        assertThat(newRefresh).isNotEqualTo(refresh);

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", refresh),
                                new jakarta.servlet.http.Cookie("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("REFRESH_REUSED"));

        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", newRefresh),
                                new jakarta.servlet.http.Cookie("csrf_token", newCsrf))
                        .header("X-CSRF-Token", newCsrf))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void superAdminLoginRequiresTotp() throws Exception {
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(seed.adminEmail, null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOTP_REQUIRED"));

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(seed.adminEmail, seed.adminOtp())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.platformAdmin").value(true))
                .andExpect(jsonPath("$.user.roles[?(@ == 'PLATFORM_ADMIN')]").exists())
                .andExpect(jsonPath("$.user.dataScope").value("ALL"));
    }

    @Test
    void fifthFailureLocksTheAccount() throws Exception {
        String email = "locked@" + seed.tenantCode + ".example";
        provisioner.createUser(seed.tenantId, seed.engineeringDeptId, email, "锁定", seed.password,
                com.teamtask.common.security.Roles.EMPLOYEE, false);
        for (int attempt = 1; attempt <= 5; attempt++) {
            String captchaId = null;
            String captchaCode = null;
            if (attempt >= 3) {
                MvcResult captcha = mockMvc.perform(get("/api/v1/auth/captcha"))
                        .andExpect(status().isOk())
                        .andReturn();
                captchaId = objectMapper.readTree(captcha.getResponse().getContentAsString()).get("captchaId").asText();
                captchaCode = redis.opsForValue().get("tt:captcha:" + captchaId);
            }
            MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(failedLogin(email, captchaId, captchaCode)))
                    .andReturn();
            if (attempt < 5) {
                assertThat(result.getResponse().getStatus()).isEqualTo(401);
            } else {
                assertThat(result.getResponse().getStatus()).isEqualTo(401);
                assertThat(objectMapper.readTree(result.getResponse().getContentAsString()).get("code").asText())
                        .isEqualTo("ACCOUNT_LOCKED");
            }
        }
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("ACCOUNT_LOCKED"));
    }

    @Test
    void mismatchedTenantHeaderIsRejected() throws Exception {
        String access = accessToken(seed.engineerEmail, null);
        mockMvc.perform(get("/api/v1/users/" + seed.engineerId)
                        .header("Authorization", "Bearer " + access)
                        .header("X-Tenant-Id", Long.toString(seed.tenantId + 1)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDENTITY_MISMATCH"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
        mockMvc.perform(get("/api/v1/users/" + seed.engineerId)
                        .header("Authorization", "Bearer " + access)
                        .header("X-Dept-Id", Long.toString(seed.salesDeptId)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDENTITY_MISMATCH"));
        mockMvc.perform(get("/api/v1/users/" + seed.engineerId)
                        .header("Authorization", "Bearer " + access)
                        .header("X-Tenant-Id", Long.toString(seed.tenantId)))
                .andExpect(status().isOk());
    }

    @Test
    void captchaAnswerLivesOnlyInRedisAndIsSingleUse() throws Exception {
        String email = "captcha@" + seed.tenantCode + ".example";
        provisioner.createUser(seed.tenantId, seed.engineeringDeptId, email, "验证码", seed.password,
                Roles.EMPLOYEE, false);
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failedLogin(email, null, null)))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failedLogin(email, null, null)))
                .andExpect(status().isUnauthorized());

        MvcResult captcha = mockMvc.perform(get("/api/v1/auth/captcha")).andExpect(status().isOk()).andReturn();
        String body = captcha.getResponse().getContentAsString();
        String id = objectMapper.readTree(body).get("captchaId").asText();
        String answer = redis.opsForValue().get("tt:captcha:" + id);
        assertThat(answer).isNotBlank();
        assertThat(body).doesNotContain(answer);
        assertThat(body.toLowerCase()).doesNotContain("<text");
        assertThat(redis.getExpire("tt:captcha:" + id)).isBetween(1L, 300L);

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failedLogin(email, id, answer)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("INVALID_CREDENTIALS"));
        assertThat(redis.opsForValue().get("tt:captcha:" + id)).isNull();
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(failedLogin(email, id, answer)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("CAPTCHA_INVALID"));
    }

    @Test
    void logoutWithExpiredAccessTokenRevokesOnlyThatRefreshFamily() throws Exception {
        MvcResult login = loginResult(seed.engineerEmail, null);
        String refresh = cookie(login, "refresh_token");
        String csrf = cookie(login, "csrf_token");
        ActiveAccount account = new ActiveAccount(
                seed.engineerId, seed.tenantId, seed.engineeringDeptId, "工程师", 1, 1, false,
                Set.of(Roles.EMPLOYEE), Set.of(Permissions.USER_READ, Permissions.DEPT_READ));
        String expired = jwt.issue(
                account,
                UUID.randomUUID().toString(),
                Instant.now().minus(Duration.ofHours(1)),
                Instant.now().minus(Duration.ofMinutes(5)));
        MvcResult logout = mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + expired)
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent())
                .andReturn();
        assertThat(header(logout, "refresh_token")).contains("Path=/api/v1/auth").contains("Max-Age=0");
        assertThat(header(logout, "csrf_token")).contains("Path=/").doesNotContain("Path=/api");
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutIsIdempotentForUnknownOrRevokedRefreshTokens() throws Exception {
        MvcResult other = loginResult(seed.leaderEmail, null);
        String otherRefresh = cookie(other, "refresh_token");
        String otherCsrf = cookie(other, "csrf_token");
        MvcResult mine = loginResult(seed.engineerEmail, null);
        String refresh = cookie(mine, "refresh_token");
        String csrf = cookie(mine, "csrf_token");

        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(cookieOf("refresh_token", "not-a-real-refresh-token"), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(cookieOf("refresh_token", otherRefresh), cookieOf("csrf_token", otherCsrf))
                        .header("X-CSRF-Token", otherCsrf))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void logoutWithValidAccessTokenBlacklistsItUntilExpiry() throws Exception {
        MvcResult login = loginResult(seed.engineerEmail, null);
        String access = objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
        String refresh = cookie(login, "refresh_token");
        String csrf = cookie(login, "csrf_token");
        String jti = objectMapper.readTree(Base64.getUrlDecoder().decode(access.split("\\.")[1])).get("jti").asText();
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header("Authorization", "Bearer " + access)
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        Long ttl = redis.getExpire("tt:revoked-jti:" + jti);
        assertThat(ttl).isBetween(1L, 900L);
        mockMvc.perform(get("/api/v1/users/" + seed.engineerId).header("Authorization", "Bearer " + access))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOKEN_REVOKED"));
    }

    @Test
    void mismatchedCsrfDoesNotLogOut() throws Exception {
        MvcResult login = loginResult(seed.engineerEmail, null);
        String refresh = cookie(login, "refresh_token");
        String csrf = cookie(login, "csrf_token");
        mockMvc.perform(post("/api/v1/auth/logout")
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf + "x"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_REJECTED"));
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(cookieOf("refresh_token", refresh), cookieOf("csrf_token", csrf))
                        .header("X-CSRF-Token", csrf))
                .andExpect(status().isOk());
    }

    @Test
    void rejectsRs384AccessTokens() throws Exception {
        String token = Jwts.builder()
                .header().type("JWT").and()
                .issuer("teamtask")
                .subject("1")
                .claim("tid", "1")
                .claim("dept", "1")
                .claim("scope_ver", 1)
                .id(UUID.randomUUID().toString())
                .issuedAt(Date.from(Instant.now()))
                .expiration(Date.from(Instant.now().plus(Duration.ofMinutes(5))))
                .signWith(keys.privateKey(), Jwts.SIG.RS384)
                .compact();
        mockMvc.perform(get("/api/v1/users/1").header("Authorization", "Bearer " + token))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void superAdminTotpIsRequiredByRoleAndCannotBeReused() throws Exception {
        AccountProvisioner.CreatedUser admin = provisioner.createUser(
                seed.tenantId, seed.engineeringDeptId, "totp@" + seed.tenantCode + ".example",
                "二次验证", seed.password, Roles.SUPER_ADMIN, true);
        TenantContext.set(seed.tenantId);
        try {
            transactionTemplate.executeWithoutResult(status -> jdbc.update(
                    "UPDATE biz.sys_user SET totp_enabled = false WHERE tenant_id = ? AND id = ?",
                    seed.tenantId, admin.id()));
        } finally {
            TenantContext.clear();
        }
        String email = "totp@" + seed.tenantCode + ".example";
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOTP_REQUIRED"));
        String otp = "%06d".formatted(com.teamtask.common.crypto.Totp.code(
                com.teamtask.common.crypto.Totp.decodeBase32(admin.totpSecret()),
                Instant.now().getEpochSecond() / 30));
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, otp)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, otp)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOTP_REUSED"));
    }

    @Test
    void platformAdminTotpIsRequiredByRole() throws Exception {
        AccountProvisioner.CreatedUser admin = provisioner.createUser(
                seed.tenantId, seed.engineeringDeptId, "platform@" + seed.tenantCode + ".example",
                "平台", seed.password, Roles.EMPLOYEE, true);
        TenantContext.set(seed.tenantId);
        try {
            transactionTemplate.executeWithoutResult(status -> jdbc.update(
                    "UPDATE biz.sys_user SET totp_enabled = false WHERE tenant_id = ? AND id = ?",
                    seed.tenantId, admin.id()));
        } finally {
            TenantContext.clear();
        }
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson("platform@" + seed.tenantCode + ".example", null)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("TOTP_REQUIRED"));
    }

    @Test
    void openApiListsLogin() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/auth/login']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/users/{id}/disable']").exists());
    }

    private MvcResult loginResult(String email, String otp) throws Exception {
        return mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, otp)))
                .andExpect(status().isOk())
                .andReturn();
    }

    private String accessToken(String email, String otp) throws Exception {
        MvcResult login = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(loginJson(email, otp)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(login.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private String loginJson(String email, String otp) throws Exception {
        return objectMapper.writeValueAsString(java.util.Map.of(
                "tenantCode", seed.tenantCode,
                "email", email,
                "password", seed.password,
                "otp", otp == null ? "" : otp));
    }

    private String failedLogin(String email, String captchaId, String captchaCode) throws Exception {
        var body = new java.util.LinkedHashMap<String, String>();
        body.put("tenantCode", seed.tenantCode);
        body.put("email", email);
        body.put("password", "WrongPass1");
        if (captchaId != null) {
            body.put("captchaId", captchaId);
            body.put("captchaCode", captchaCode);
        }
        return objectMapper.writeValueAsString(body);
    }

    private static void assertRs256Lifetime(String token) throws Exception {
        String[] parts = token.split("\\.");
        JsonNode header = new ObjectMapper().readTree(Base64.getUrlDecoder().decode(parts[0]));
        JsonNode payload = new ObjectMapper().readTree(Base64.getUrlDecoder().decode(parts[1]));
        assertThat(header.get("alg").asText()).isEqualTo("RS256");
        assertThat(payload.get("exp").asLong() - payload.get("iat").asLong()).isEqualTo(900);
    }

    private static jakarta.servlet.http.Cookie cookieOf(String name, String value) {
        return new jakarta.servlet.http.Cookie(name, value);
    }

    private static String cookie(MvcResult result, String name) {
        jakarta.servlet.http.Cookie cookie = result.getResponse().getCookie(name);
        assertThat(cookie).isNotNull();
        return cookie.getValue();
    }

    private static String header(MvcResult result, String cookieName) {
        return result.getResponse().getHeaders("Set-Cookie").stream()
                .filter(value -> value.startsWith(cookieName + "="))
                .findFirst()
                .orElseThrow();
    }
}
