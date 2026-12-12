package com.teamtask.llmgw.provider;

import com.teamtask.llmgw.web.GatewayException;

public final class ReplayChatProvider implements ChatProvider {

    private final ReplayStore store;
    private final ChatProvider fallback;
    private final boolean strict;

    public ReplayChatProvider(ReplayStore store, ChatProvider fallback, boolean strict) {
        this.store = store;
        this.fallback = fallback;
        this.strict = strict;
    }

    @Override
    public ProviderResult complete(ProviderChatRequest request) {
        return store.find(request.fingerprint()).orElseGet(() -> {
            if (strict) {
                throw new GatewayException(404, "REPLAY_MISS", "严格回放没有匹配的录制");
            }
            return fallback.complete(request);
        });
    }
}