package com.teamtask.llmgw.config;

import java.util.concurrent.atomic.AtomicInteger;

public final class MemoryConfigVersionStore implements ConfigVersionStore {

    private final AtomicInteger version = new AtomicInteger(1);
    private String content = "";

    @Override
    public int initialize(String contentJson) {
        this.content = contentJson;
        return version.get();
    }

    @Override
    public synchronized int bump(String contentJson, long updatedBy) {
        this.content = contentJson;
        return version.incrementAndGet();
    }

    @Override
    public synchronized void reset(int next, String contentJson) {
        this.content = contentJson;
        version.set(next);
    }

    public String content() {
        return content;
    }
}
