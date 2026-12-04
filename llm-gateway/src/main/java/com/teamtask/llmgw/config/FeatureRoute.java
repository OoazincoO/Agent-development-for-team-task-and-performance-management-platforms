package com.teamtask.llmgw.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record FeatureRoute(
        String tier,
        Double temperature,
        @JsonProperty("max_tokens") Integer maxTokens,
        @JsonProperty("fallback_model") String fallbackModel,
        @JsonProperty("fallback_tier") String fallbackTier,
        @JsonProperty("repair_retries") Integer repairRetries,
        Map<String, String> timeouts
) {
    public int repairLimit() {
        return repairRetries == null ? 1 : repairRetries;
    }
}