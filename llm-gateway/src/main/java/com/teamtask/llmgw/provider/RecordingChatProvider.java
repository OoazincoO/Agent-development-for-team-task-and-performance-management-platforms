package com.teamtask.llmgw.provider;

public final class RecordingChatProvider implements ChatProvider {

    private final ChatProvider delegate;
    private final ReplayStore store;

    public RecordingChatProvider(ChatProvider delegate, ReplayStore store) {
        this.delegate = delegate;
        this.store = store;
    }

    @Override
    public ProviderResult complete(ProviderChatRequest request) {
        ProviderResult result = delegate.complete(request);
        store.record(request.fingerprint(), result);
        return result;
    }
}