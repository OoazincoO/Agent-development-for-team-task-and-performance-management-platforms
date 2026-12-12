package com.teamtask.llmgw.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record TierDefinition(
        String model,
        boolean thinking,
        @JsonProperty("reasoning_effort") String reasoningEffort
) {
}