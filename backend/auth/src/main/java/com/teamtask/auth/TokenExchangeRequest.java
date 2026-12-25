package com.teamtask.auth;

import com.fasterxml.jackson.annotation.JsonProperty;

public record TokenExchangeRequest(
        @JsonProperty("grant_type") String grantType,
        @JsonProperty("subject_token") String subjectToken,
        @JsonProperty("subject_token_type") String subjectTokenType,
        @JsonProperty("requested_token_type") String requestedTokenType,
        String actor,
        String scope,
        @JsonProperty("trace_id") String traceId,
        Boolean reexchangeable
) {
}
