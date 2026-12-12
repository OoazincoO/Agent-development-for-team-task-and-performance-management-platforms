package com.teamtask.llmgw.provider;

import com.teamtask.llmgw.config.Hashes;

import java.util.List;

public record ProviderChatRequest(
        long tenantId,
        String feature,
        String logicalModel,
        String actualModel,
        boolean thinkingEnabled,
        String reasoningEffort,
        List<ChatMessage> messages,
        Double temperature,
        Integer maxTokens,
        boolean expectJson
) {
    public ProviderChatRequest {
        messages = List.copyOf(messages);
    }

    public String fingerprint() {
        StringBuilder raw = new StringBuilder();
        raw.append(feature).append('|').append(logicalModel).append('|').append(actualModel).append('|')
                .append(thinkingEnabled).append('|').append(temperature).append('|').append(maxTokens);
        for (ChatMessage message : messages) {
            raw.append('\n').append(message.role()).append(':').append(message.content());
        }
        return Hashes.sha256(raw.toString());
    }
}