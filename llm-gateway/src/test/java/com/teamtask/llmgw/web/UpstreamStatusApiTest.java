package com.teamtask.llmgw.web;

import com.teamtask.llmgw.provider.ChatProvider;
import com.teamtask.llmgw.provider.ChatProviderResolver;
import com.teamtask.llmgw.provider.ProviderChatRequest;
import com.teamtask.llmgw.provider.ProviderResult;
import com.teamtask.llmgw.provider.UpstreamCallException;
import com.teamtask.llmgw.usage.LlmUsageRecord;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class UpstreamStatusApiTest extends GatewayWebTest {

    @Autowired
    ScriptedProvider scripted;

    @BeforeEach
    void resetFaults() {
        scripted.calls.set(0);
        scripted.status = 401;
    }

    @Test
    void status401DoesNotRetryAndBlocksTheNextCall() throws Exception {
        scripted.status = 401;
        postChat().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_AUTH_FAILED"))
                .andExpect(header().string("X-Degrade-Reason", "UPSTREAM_AUTH"))
                .andExpect(header().string("X-Degrade-Tier", "RULE_TEMPLATE"))
                .andExpect(header().string("X-Model-Final", "RULE_TEMPLATE"));
        postChat().andExpect(status().isServiceUnavailable());
        assertThat(scripted.calls).hasValue(1);
        assertThat(usage.findAll()).allSatisfy(row -> {
            assertThat(row.upstreamStatus()).isEqualTo(401);
            assertThat(row.degradeReason()).isEqualTo("UPSTREAM_AUTH");
            assertThat(row.degraded()).isTrue();
        });
        assertThat(usage.findAll().get(0).attemptCount()).isEqualTo(1);
        assertNoModeField();
    }

    @Test
    void status402DoesNotRetry() throws Exception {
        scripted.status = 402;
        postChat().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("UPSTREAM_BALANCE_INSUFFICIENT"))
                .andExpect(header().string("X-Degrade-Reason", "UPSTREAM_BALANCE"));
        postChat().andExpect(status().isServiceUnavailable());
        assertThat(scripted.calls).hasValue(1);
        LlmUsageRecord first = usage.findAll().get(0);
        assertThat(first.upstreamStatus()).isEqualTo(402);
        assertThat(first.attemptCount()).isEqualTo(1);
        assertThat(first.degradeReason()).isEqualTo("UPSTREAM_BALANCE");
    }

    private org.springframework.test.web.servlet.ResultActions postChat() throws Exception {
        return mockMvc.perform(post("/v1/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .header("X-AI-Feature", "DECOMPOSE")
                .content("""
                        {"model":"chat","messages":[{"role":"user","content":"hi"}]}
                        """));
    }

    private void assertNoModeField() {
        assertThat(usage.findAll()).allSatisfy(row -> assertThat(row.degradeReason()).doesNotContain("mode"));
    }

    @TestConfiguration
    static class Faults {
        @Bean
        ScriptedProvider scriptedProvider() {
            return new ScriptedProvider();
        }

        @Bean
        @Primary
        ChatProviderResolver resolver(ScriptedProvider provider) {
            return new ChatProviderResolver() {
                @Override
                public ChatProvider current() {
                    return provider;
                }

                @Override
                public String usageCallMode() {
                    return "LIVE";
                }
            };
        }
    }

    static final class ScriptedProvider implements ChatProvider {
        final AtomicInteger calls = new AtomicInteger();
        volatile int status = 401;

        @Override
        public ProviderResult complete(ProviderChatRequest request) {
            calls.incrementAndGet();
            throw UpstreamCallException.fromStatus(status);
        }
    }
}