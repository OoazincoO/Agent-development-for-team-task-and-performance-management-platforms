package com.teamtask.llmgw.credential;

import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

@Component
public class UpstreamHealth {

    private final AtomicReference<String> blocked = new AtomicReference<>();

    public void block(String reason) {
        blocked.set(reason);
    }

    public void clear() {
        blocked.set(null);
    }

    public Optional<String> blocked() {
        return Optional.ofNullable(blocked.get());
    }
}