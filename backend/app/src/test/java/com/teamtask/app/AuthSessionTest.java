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

import java.util.Base64;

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
        assertThat(header(login, "refresh_token")).contains("HttpOnly").contains("SameSite=Strict");
        assertThat(header(login, "csrf_token")).doesNotContain("HttpOnly");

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
                captchaCode = objectMapper.readTree(captcha.getResponse().getContentAsString())
                        .get("imageSvg").asText().replaceAll("(?s).*<text[^>]*>", "").replaceAll("</text>.*", "").trim();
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
    void openApiListsLogin() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/v1/auth/login']").exists())
                .andExpect(jsonPath("$.paths['/api/v1/users/{id}/disable']").exists());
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
