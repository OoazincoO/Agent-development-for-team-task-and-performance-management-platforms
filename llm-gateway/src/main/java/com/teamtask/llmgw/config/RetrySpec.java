package com.teamtask.llmgw.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonIgnoreProperties(ignoreUnknown = true)
public record RetrySpec(
        @JsonProperty("max_attempts") Integer maxAttempts
) {
}