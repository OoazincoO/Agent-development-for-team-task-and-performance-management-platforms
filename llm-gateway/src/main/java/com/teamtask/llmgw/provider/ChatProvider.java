package com.teamtask.llmgw.provider;

public interface ChatProvider {

    ProviderResult complete(ProviderChatRequest request);
}
