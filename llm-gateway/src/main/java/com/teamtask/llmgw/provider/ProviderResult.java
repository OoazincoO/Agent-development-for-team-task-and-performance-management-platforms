package com.teamtask.llmgw.provider;

public record ProviderResult(
        String content,
        String finishReason,
        int cacheHitTokens,
        int cacheMissTokens,
        int outputTokens,
        int reasoningTokens,
        boolean reasoningContentReturned,
        boolean tokenEstimated
) {
}