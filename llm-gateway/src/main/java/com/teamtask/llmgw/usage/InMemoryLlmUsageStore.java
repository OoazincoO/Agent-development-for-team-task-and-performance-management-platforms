package com.teamtask.llmgw.usage;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

public final class InMemoryLlmUsageStore implements LlmUsageStore {

    private final List<LlmUsageRecord> rows = new CopyOnWriteArrayList<>();

    @Override
    public void insert(LlmUsageRecord record) {
        if (record.inputTokens() != record.promptCacheHitTokens() + record.promptCacheMissTokens()) {
            throw new IllegalStateException("input_tokens must equal prompt_cache_hit_tokens + prompt_cache_miss_tokens");
        }
        rows.add(record);
    }

    @Override
    public List<LlmUsageRecord> findAll() {
        return List.copyOf(rows);
    }

    public void clear() {
        rows.clear();
    }
}
