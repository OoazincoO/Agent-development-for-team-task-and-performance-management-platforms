package com.teamtask.llmgw.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record RoutingDocument(
        String version,
        String provider,
        @JsonProperty("base_url_allowlist") List<String> baseUrlAllowlist,
        @JsonProperty("model_allowlist") List<String> modelAllowlist,
        Map<String, TierDefinition> tiers,
        Map<String, FeatureRoute> features,
        RetrySpec retry
) {

    public RoutingDocument withTierModel(String tier, String model) {
        Map<String, TierDefinition> copy = new LinkedHashMap<>(tiers);
        TierDefinition current = copy.get(tier);
        if (current == null) {
            throw new InvalidRoutingConfigException("未知逻辑档位: " + tier);
        }
        copy.put(tier, new TierDefinition(model, current.thinking(), current.reasoningEffort()));
        return new RoutingDocument(version, provider, baseUrlAllowlist, modelAllowlist, Map.copyOf(copy), features, retry);
    }

    public int maxRetries() {
        if (retry == null || retry.maxAttempts() == null) {
            return 1;
        }
        return retry.maxAttempts();
    }
}
