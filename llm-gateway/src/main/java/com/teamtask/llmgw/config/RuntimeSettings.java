package com.teamtask.llmgw.config;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.llmgw.web.GatewayException;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicReference;

@Component
public class RuntimeSettings {

    private final RoutingConfigLoader loader;
    private final ConfigVersionStore versions;
    private final ObjectMapper json;
    private final AtomicReference<Snapshot> current = new AtomicReference<>();

    public RuntimeSettings(RoutingConfigLoader loader, ConfigVersionStore versions, ObjectMapper json) {
        this.loader = loader;
        this.versions = versions;
        this.json = json;
        RoutingDocument loaded = loader.loadDefault();
        int version = versions.initialize(canonical(loaded));
        current.set(new Snapshot(version, loaded));
    }

    public RoutingDocument document() {
        return current.get().document();
    }

    public int version() {
        return current.get().version();
    }

    public synchronized int updateTierModel(String tier, String model, long updatedBy) {
        RoutingDocument existing = document();
        if (!existing.tiers().containsKey(tier)) {
            throw new GatewayException(404, "UNKNOWN_TIER", "未知逻辑档位");
        }
        if (existing.modelAllowlist() == null || !existing.modelAllowlist().contains(model)) {
            throw new GatewayException(422, "MODEL_NOT_ALLOWED", "型号不在部署允许列表中");
        }
        RoutingDocument next = existing.withTierModel(tier, model);
        loader.validate(next);
        int version = versions.bump(canonical(next), updatedBy);
        current.set(new Snapshot(version, next));
        return version;
    }

    public synchronized int bump(String reason, long updatedBy) {
        int version = versions.bump(canonical(document()), updatedBy);
        current.set(new Snapshot(version, document()));
        return version;
    }

    public synchronized void restoreFactoryDefaults() {
        RoutingDocument loaded = loader.loadDefault();
        versions.reset(1, canonical(loaded));
        current.set(new Snapshot(1, loaded));
    }

    private String canonical(RoutingDocument value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private record Snapshot(int version, RoutingDocument document) {
    }
}