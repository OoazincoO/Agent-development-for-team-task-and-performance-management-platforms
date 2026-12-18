package com.teamtask.llmgw.web;

import com.teamtask.llmgw.credential.CredentialService;
import com.teamtask.llmgw.credential.LoggingCredentialAuditSink;
import com.teamtask.llmgw.usage.LlmUsageRecord;
import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.slf4j.LoggerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class GatewayApiTest extends GatewayWebTest {

    private static final String KEY = "sk-test-not-a-real-key-abcd";

    @Autowired
    CredentialService credentialService;

    @Test
    void healthIsUpInMockMode() throws Exception {
        String health = mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(health).contains("\"status\":\"UP\"");
        assertThat(health).contains("\"upstream\":\"mock\"");
        assertThat(health).contains("modelConfigVersion");
    }

    @Test
    void chatRoutesLogicalModelAndRecordsUsage() throws Exception {
        MvcResult result = mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .header("X-Prompt-Version", "decompose.system@v1")
                        .content("""
                                {"model":"chat","messages":[{"role":"user","content":"拆一下"}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Model-Final", "chat:deepseek-flash"))
                .andExpect(header().string("X-Config-Version", "1"))
                .andExpect(header().string("X-Call-Mode", "MOCK"))
                .andExpect(header().string("X-Degraded", "false"))
                .andExpect(jsonPath("$.model").value("chat"))
                .andExpect(jsonPath("$.choices[0].message.content").value(org.hamcrest.Matchers.containsString("模拟对话模型")))
                .andReturn();

        String requestId = result.getResponse().getHeader("X-Gateway-Request-Id");
        LlmUsageRecord row = usage.findByRequestId(requestId).orElseThrow();
        assertThat(row.logicalModel()).isEqualTo("chat");
        assertThat(row.actualModel()).isEqualTo("deepseek-flash");
        assertThat(row.thinkingMode()).isEqualTo("DISABLED");
        assertThat(row.reasoningTokens()).isZero();
        assertThat(row.reasoningContentReturned()).isFalse();
        assertThat(row.callMode()).isEqualTo("MOCK");
        assertThat(row.inputTokens()).isEqualTo(row.promptCacheHitTokens() + row.promptCacheMissTokens());
        assertThat(row.promptCacheHitTokens()).isPositive();
        assertThat(row.promptCacheMissTokens()).isPositive();
        assertThat(row.repairRetries()).isZero();
        assertThat(row.degradeReason()).isNull();
        assertThat(row.costGuardTriggered()).isFalse();
        assertThat(row.modelConfigVersion()).isEqualTo(1);
        assertThat(row.credentialId()).isNull();
        assertThat(row.priceBand()).isIn("PEAK", "OFF_PEAK");
        assertThat(row.status()).isEqualTo("OK");
    }

    @Test
    void rejectsConcreteModelNames() throws Exception {
        mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"model":"deepseek-flash","messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("MODEL_NOT_ALLOWED"));
    }

    @Test
    void configVersionChangesWhenTierMappingChanges() throws Exception {
        mockMvc.perform(put("/admin/v1/model-settings/tiers/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("{\"model\":\"deepseek-v4-pro\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.model_config_version").value(2))
                .andExpect(jsonPath("$.thinking").value(false));

        mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"model":"chat","messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Config-Version", "2"))
                .andExpect(header().string("X-Model-Final", "chat:deepseek-v4-pro"));

        LlmUsageRecord row = usage.findAll().get(usage.findAll().size() - 1);
        assertThat(row.actualModel()).isEqualTo("deepseek-v4-pro");
        assertThat(row.logicalModel()).isEqualTo("chat");
        assertThat(row.thinkingMode()).isEqualTo("DISABLED");
        assertThat(row.modelConfigVersion()).isEqualTo(2);
    }

    @Test
    void mockStreamEmitsSseChunks() throws Exception {
        MvcResult async = mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DAILY_REPORT")
                        .content("""
                                {"model":"feature-default","stream":true,"messages":[{"role":"user","content":"日报"}]}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        async.getAsyncResult(5_000);
        String body = mockMvc.perform(asyncDispatch(async))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", org.hamcrest.Matchers.containsString("text/event-stream")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).contains("chat.completion.chunk");
        assertThat(body).contains("[DONE]");
        assertThat(body.split("data:", -1).length).isGreaterThan(3);
        assertThat(joinContent(body)).contains("模拟对话模型");
    }

    @Test
    void streamRepairEmitsRepairingThenFixedJson() throws Exception {
        MvcResult async = mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"model":"chat","stream":true,"messages":[{"role":"user","content":"MOCK_INVALID_JSON"}],
                                 "metadata":{"schema_id":"decompose/output@v1"}}
                                """))
                .andExpect(request().asyncStarted())
                .andReturn();
        async.getAsyncResult(5_000);
        String body = mockMvc.perform(asyncDispatch(async))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("{\"status\":\"repairing\"}");
        assertThat(joinContent(body)).contains("repaired");
        assertThat(joinContent(body)).doesNotContain("   ");
        String requestId = async.getResponse().getHeader("X-Gateway-Request-Id");
        LlmUsageRecord row = usage.findByRequestId(requestId).orElseThrow();
        assertThat(row.repairRetries()).isEqualTo(1);
        assertThat(row.repairKind()).isEqualTo("SCHEMA");
        assertThat(row.schemaValid()).isTrue();
        assertThat(row.streamRepairing()).isTrue();
    }

    @Test
    void repairIsExhaustedAfterOneAttempt() throws Exception {
        MvcResult created = mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"model":"chat","messages":[{"role":"user","content":"原始"}]}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        String originalId = created.getResponse().getHeader("X-Gateway-Request-Id");
        mockMvc.perform(post("/v1/chat/completions/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"gateway_request_id":"%s","repair_kind":"BUSINESS_RULE",
                                 "errors":[{"code":"DEP_CYCLE","path":"subtasks[2].dependsOn"}]}
                                """.formatted(originalId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.choices[0].message.content").value(org.hamcrest.Matchers.containsString("repaired")));

        mockMvc.perform(post("/v1/chat/completions/repair")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"gateway_request_id":"%s","repair_kind":"BUSINESS_RULE",
                                 "errors":[{"code":"DEP_CYCLE","path":"subtasks[2].dependsOn"}]}
                                """.formatted(originalId)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("REPAIR_EXHAUSTED"));
        assertThat(usage.findAll()).anyMatch(row -> "REPAIR_EXHAUSTED".equals(row.errorCode()) && row.repairRetries() == 1);
    }

    @Test
    void credentialApiNeverReturnsPlaintextAndKeepsOldKeyWhenVerificationFails() throws Exception {
        String saved = mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"%s","updated_by":7}
                                """.formatted(KEY)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(saved).doesNotContain(KEY);
        assertThat(saved).contains("****abcd");
        assertThat(saved).doesNotContain("key_ciphertext");
        assertThat(saved).contains("credential_id");

        String view = mockMvc.perform(get("/admin/v1/model-settings/credential")
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(view).doesNotContain(KEY);
        assertThat(view).contains("****abcd");

        assertThat(credentialService.loadForCall(1L).orElseThrow().apiKey()).isEqualTo(KEY);
        assertThat(credentials.findPlatformDefault().orElseThrow().toString()).doesNotContain(KEY);

        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"sk-invalid-other-wxyz","updated_by":7}
                                """))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("CREDENTIAL_VERIFY_FAILED"));
        assertThat(credentialService.loadForCall(1L).orElseThrow().apiKey()).isEqualTo(KEY);
        assertThat(credentials.findPlatformDefault().orElseThrow().keyLast4()).isEqualTo("abcd");
    }

    @Test
    void nonAdminCannotReadCredentialAndForeignBaseUrlIsRejected() throws Exception {
        mockMvc.perform(get("/admin/v1/model-settings/credential"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("ADMIN_FORBIDDEN"));
        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://evil.example","api_key":"%s","updated_by":1}
                                """.formatted(KEY)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("BASE_URL_NOT_ALLOWED"));
        assertThat(credentials.findPlatformDefault()).isEmpty();
    }

    @Test
    void credentialWriteAllowsOnlyPlatformDefaultKey() throws Exception {
        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"%s","updated_by":1}
                                """.formatted(KEY)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.platform_default").value(true))
                .andExpect(jsonPath("$.tenant_id").doesNotExist());

        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"tenant_id":2,"base_url":"https://api.deepseek.com","api_key":"sk-test-not-a-real-key-wxyz","updated_by":1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CREDENTIAL_SCOPE_NOT_ALLOWED"));
        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"scope":"tenant:9","base_url":"https://api.deepseek.com","api_key":"sk-test-not-a-real-key-wxyz","updated_by":1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CREDENTIAL_SCOPE_NOT_ALLOWED"));
        mockMvc.perform(put("/admin/v1/model-settings/credential?tenant_id=2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"sk-test-not-a-real-key-wxyz","updated_by":1}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("CREDENTIAL_SCOPE_NOT_ALLOWED"));

        assertThat(credentials.findActive(2L)).isEmpty();
        assertThat(credentials.findPlatformDefault().orElseThrow().keyLast4()).isEqualTo("abcd");
        assertThat(credentialService.loadForCall(1L).orElseThrow().apiKey()).isEqualTo(KEY);
    }

    @Test
    void credentialChangesAreAuditedWithLast4AndAuthenticatedActor() throws Exception {
        Logger auditLog = (Logger) LoggerFactory.getLogger(LoggingCredentialAuditSink.class);
        auditLog.setLevel(Level.INFO);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        auditLog.addAppender(appender);
        try {
        String created = mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"%s","updated_by":999}
                                """.formatted(KEY)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(created).contains("\"updated_by\":42");
        assertThat(created).doesNotContain("999");

        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"sk-test-not-a-real-key-wxyz","updated_by":999}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(put("/admin/v1/model-settings/credential")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER")
                        .content("""
                                {"base_url":"https://api.deepseek.com","api_key":"sk-invalid-other-zzzz","updated_by":999}
                                """))
                .andExpect(status().isUnprocessableEntity());

        mockMvc.perform(post("/admin/v1/model-settings/credential/revoke")
                        .header("X-Actor-Role", "PLATFORM_ADMIN")
                        .header("Authorization", "Bearer dev:1:-:42:USER"))
                .andExpect(status().isOk());

        var lines = appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
        assertThat(lines).hasSize(4);
        assertThat(lines.get(0)).contains("action=MODEL_KEY_CREATED").contains("result=SUCCESS")
                .contains("actor_user_id=42").contains("credential_id=").contains("request_id=").contains("key_last4=abcd").contains("at=");
        assertThat(lines.get(1)).contains("action=MODEL_KEY_REPLACED").contains("result=SUCCESS")
                .contains("actor_user_id=42").contains("key_last4=wxyz");
        assertThat(lines.get(2)).contains("action=MODEL_KEY_VERIFY_FAILED").contains("result=FAILURE")
                .contains("actor_user_id=42").contains("credential_id=null").contains("request_id=null").contains("key_last4=zzzz");
        assertThat(lines.get(3)).contains("action=MODEL_KEY_REVOKED").contains("result=SUCCESS")
                .contains("actor_user_id=42").contains("key_last4=wxyz");
        assertThat(lines).allSatisfy(line -> {
            assertThat(line).doesNotContain(KEY);
            assertThat(line).doesNotContain("sk-test-not-a-real-key-wxyz");
            assertThat(line).doesNotContain("sk-invalid-other-zzzz");
            assertThat(line).doesNotContain("actor_user_id=999");
            assertThat(line).doesNotContain("ciphertext");
            assertThat(line).doesNotContain("fingerprint");
        });
        } finally {
            auditLog.detachAppender(appender);
        }
    }

    @Test
    void identityMismatchDoesNotCallTheModel() throws Exception {
        mockMvc.perform(post("/v1/chat/completions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("Authorization", "Bearer dev:1:-:20:USER")
                        .header("X-Tenant-Id", "9")
                        .header("X-AI-Feature", "DECOMPOSE")
                        .content("""
                                {"model":"chat","messages":[{"role":"user","content":"hi"}]}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("IDENTITY_MISMATCH"));
        assertThat(usage.findAll()).singleElement().satisfies(row -> {
            assertThat(row.status()).isEqualTo("REJECTED");
            assertThat(row.errorCode()).isEqualTo("IDENTITY_MISMATCH");
            assertThat(row.tenantId()).isEqualTo(1L);
        });
    }

    private static String joinContent(String sse) {
        Matcher matcher = Pattern.compile("\"content\":\"(.*?)\"").matcher(sse);
        StringBuilder joined = new StringBuilder();
        while (matcher.find()) {
            joined.append(matcher.group(1));
        }
        return joined.toString();
    }
}