package com.teamtask.llmgw.provider;

import com.teamtask.llmgw.config.GatewayProperties;
import org.springframework.stereotype.Component;

@Component
public class ProviderSelector implements ChatProviderResolver {

    private final GatewayProperties properties;
    private final MockChatProvider mock;
    private final DeepSeekChatProvider deepseek;
    private final ReplayStore replayStore;

    public ProviderSelector(GatewayProperties properties, MockChatProvider mock, DeepSeekChatProvider deepseek,
                            ReplayStore replayStore) {
        this.properties = properties;
        this.mock = mock;
        this.deepseek = deepseek;
        this.replayStore = replayStore;
    }

    @Override
    public ChatProvider current() {
        ChatProvider delegate = properties.liveUpstream() ? deepseek : mock;
        return switch (properties.getCallMode()) {
            case "REPLAY_STRICT" -> new ReplayChatProvider(replayStore, delegate, true);
            case "REPLAY_FIRST" -> new ReplayChatProvider(replayStore, delegate, false);
            case "RECORD" -> new RecordingChatProvider(delegate, replayStore);
            default -> delegate;
        };
    }

    @Override
    public String usageCallMode() {
        return switch (properties.getCallMode()) {
            case "REPLAY_STRICT", "REPLAY_FIRST" -> "REPLAY";
            case "RECORD" -> properties.liveUpstream() ? "RECORD" : "MOCK";
            default -> properties.liveUpstream() ? "LIVE" : "MOCK";
        };
    }
}