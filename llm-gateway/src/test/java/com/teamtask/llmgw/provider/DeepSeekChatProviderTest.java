package com.teamtask.llmgw.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.credential.CredentialService;
import com.teamtask.llmgw.credential.ResolvedCredential;
import com.teamtask.llmgw.web.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DeepSeekChatProviderTest {

    @Test
    void chatRequestDisablesThinkingAndStripsMetadata() {
        CapturingTransport transport = new CapturingTransport(200, """
                {"choices":[{"message":{"content":"ok"},"finish_reason":"stop"}],
                 "usage":{"prompt_tokens":10,"completion_tokens":2,"prompt_cache_hit_tokens":3,"prompt_cache_miss_tokens":7}}
                """);
        DeepSeekChatProvider provider = provider(transport, "https://api.deepseek.com");
        ProviderResult result = provider.complete(request(false, null));
        assertThat(transport.body).contains("\"type\":\"disabled\"");
        assertThat(transport.body).doesNotContain("metadata");
        assertThat(transport.body).doesNotContain("deepseek-secret");
        assertThat(transport.uri).isEqualTo("https://api.deepseek.com/v1/chat/completions");
        assertThat(result.cacheHitTokens()).isEqualTo(3);
        assertThat(result.cacheMissTokens()).isEqualTo(7);
        assertThat(result.cacheHitTokens() + result.cacheMissTokens()).isEqualTo(10);
    }

    @Test
    void reasonerRequestEnablesThinking() {
        CapturingTransport transport = new CapturingTransport(200, """
                {"choices":[{"message":{"content":"ok","reasoning_content":"think"},"finish_reason":"stop"}],
                 "usage":{"prompt_cache_hit_tokens":0,"prompt_cache_miss_tokens":1,"completion_tokens":4,
                          "completion_tokens_details":{"reasoning_tokens":2}}}
                """);
        provider(transport, "https://api.deepseek.com").complete(new ProviderChatRequest(
                1, "EFFICIENCY_REPORT", "reasoner", "deepseek-v4-pro", true, "high",
                List.of(new ChatMessage("user", "hi")), null, 20, false));
        assertThat(transport.body).contains("\"type\":\"enabled\"");
        assertThat(transport.body).contains("\"reasoning_effort\":\"high\"");
        assertThat(transport.body).doesNotContain("temperature");
    }

    @Test
    void doesNotCallTransportWhenBaseUrlIsOutsideAllowlist() {
        CapturingTransport transport = new CapturingTransport(200, "{}");
        assertThatThrownBy(() -> provider(transport, "https://evil.example").complete(request(false, null)))
                .isInstanceOf(GatewayException.class);
        assertThat(transport.calls).hasValue(0);
    }

    private static DeepSeekChatProvider provider(CapturingTransport transport, String baseUrl) {
        CredentialService credentials = mock(CredentialService.class);
        when(credentials.loadForCall(1L)).thenReturn(Optional.of(
                new ResolvedCredential(9L, true, baseUrl, "sk-test-not-a-real-key-abcd")));
        return new DeepSeekChatProvider(transport, credentials, new GatewayProperties(), new ObjectMapper());
    }

    private static ProviderChatRequest request(boolean thinking, String effort) {
        return new ProviderChatRequest(1, "DECOMPOSE", "chat", "deepseek-flash", thinking, effort,
                List.of(new ChatMessage("user", "hi")), 0.3, 20, false);
    }

    private static final class CapturingTransport implements DeepSeekTransport {
        private final int status;
        private final String response;
        private final AtomicInteger calls = new AtomicInteger();
        private String body;
        private String uri;

        private CapturingTransport(int status, String response) {
            this.status = status;
            this.response = response;
        }

        @Override
        public DeepSeekHttpResponse exchange(DeepSeekHttpRequest request) {
            calls.incrementAndGet();
            this.body = request.body();
            this.uri = request.uri().toString();
            return new DeepSeekHttpResponse(status, response);
        }
    }
}