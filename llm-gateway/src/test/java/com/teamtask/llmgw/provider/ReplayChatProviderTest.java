package com.teamtask.llmgw.provider;

import com.teamtask.llmgw.web.GatewayException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReplayChatProviderTest {

    @Test
    void strictReplayHitsRecordingAndMissesUnknownInput() {
        ReplayStore store = new ReplayStore();
        ProviderChatRequest recorded = request("hello");
        store.record(recorded.fingerprint(), new ProviderResult("recorded-answer", "stop", 2, 2, 3, 0, false, false));
        ReplayChatProvider replay = new ReplayChatProvider(store, request -> {
            throw new AssertionError("strict replay must not call upstream");
        }, true);

        assertThat(replay.complete(recorded).content()).isEqualTo("recorded-answer");
        assertThatThrownBy(() -> replay.complete(request("other")))
                .isInstanceOf(GatewayException.class)
                .extracting("code")
                .isEqualTo("REPLAY_MISS");
    }

    private static ProviderChatRequest request(String content) {
        return new ProviderChatRequest(1, "DECOMPOSE", "chat", "deepseek-flash", false, null,
                List.of(new ChatMessage("user", content)), 0.2, 16, false);
    }
}