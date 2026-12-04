package com.teamtask.llmgw.provider;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class ReplayStore {

    private final ConcurrentHashMap<String, ProviderResult> recorded = new ConcurrentHashMap<>();

    public void record(String fingerprint, ProviderResult result) {
        recorded.put(fingerprint, result);
    }

    public Optional<ProviderResult> find(String fingerprint) {
        return Optional.ofNullable(recorded.get(fingerprint));
    }

    public void clear() {
        recorded.clear();
    }
}