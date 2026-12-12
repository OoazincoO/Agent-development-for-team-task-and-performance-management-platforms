package com.teamtask.llmgw.provider;

public interface ChatProviderResolver {

    ChatProvider current();

    String usageCallMode();
}