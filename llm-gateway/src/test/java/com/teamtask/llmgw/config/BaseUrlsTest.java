package com.teamtask.llmgw.config;

import com.teamtask.llmgw.web.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BaseUrlsTest {

    private final List<String> allowlist = List.of("https://api.deepseek.com");

    @Test
    void acceptsDefaultAndTrailingSlash() {
        BaseUrls.requireAllowed("https://api.deepseek.com", allowlist);
        BaseUrls.requireAllowed("https://api.deepseek.com/", allowlist);
        assertThat(BaseUrls.chatCompletions("https://api.deepseek.com"))
                .isEqualTo("https://api.deepseek.com/v1/chat/completions");
    }

    @Test
    void rejectsHostsOutsideTheAllowlist() {
        assertThatThrownBy(() -> BaseUrls.requireAllowed("https://evil.example", allowlist))
                .isInstanceOf(GatewayException.class);
        assertThatThrownBy(() -> BaseUrls.requireAllowed("https://api.deepseek.com.evil.example", allowlist))
                .isInstanceOf(GatewayException.class);
        assertThatThrownBy(() -> BaseUrls.requireAllowed("http://api.deepseek.com", allowlist))
                .isInstanceOf(GatewayException.class);
        assertThatThrownBy(() -> BaseUrls.requireAllowed("https://user:secret@api.deepseek.com", allowlist))
                .isInstanceOf(GatewayException.class);
    }
}