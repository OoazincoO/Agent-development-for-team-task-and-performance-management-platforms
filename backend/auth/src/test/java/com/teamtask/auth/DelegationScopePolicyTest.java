package com.teamtask.auth;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class DelegationScopePolicyTest {

    @Test
    void readScopesOnlyAllowMatchingContractReads() {
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/tasks", Set.of("task:read"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/tasks/42", Set.of("task:read"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/tasks/board", Set.of("task:read"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/reports", Set.of("task:read"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/me/day-activity", Set.of("task:read"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/me/day-activity", Set.of("report:read"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/auth/me", Set.of("task:read"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("POST", "/api/v1/tasks", Set.of("task:read"))).isFalse();
    }

    @Test
    void writeScopesOnlyAllowMatchingContractWrites() {
        assertThat(DelegationScopePolicy.allowed("POST", "/api/v1/tasks/9/subtasks:batch", Set.of("task:write"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("POST", "/api/v1/tasks:batch-close", Set.of("task:write"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("PUT", "/api/v1/reports/2026-11-30/draft", Set.of("report:write"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("PUT", "/api/v1/reports/2026-1-30/draft", Set.of("report:write"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("PUT", "/api/v1/reports/today/draft", Set.of("report:write"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/tasks/9", Set.of("task:write"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("POST", "/api/v1/tasks/9/subtasks:batch", Set.of("report:write"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("PUT", "/api/v1/reports/2026-11-30/draft", Set.of("task:write"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("POST", "/api/v1/reports", Set.of("report:write"))).isFalse();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/me/day-activity", Set.of("task:read", "report:read"))).isTrue();
        assertThat(DelegationScopePolicy.allowed("GET", "/api/v1/me/day-activity", Set.of("task:read"))).isFalse();
    }
}
