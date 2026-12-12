package com.teamtask.llmgw.usage;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationSqlTest {

    @Test
    void migrationDeclaresCredentialEnvelopeAndUsageFields() throws Exception {
        String sql = Files.readString(Path.of("src/main/resources/db/migration/V1__llmgw_credential_and_usage.sql"));
        assertThat(sql).contains("CREATE TABLE llmgw.model_credential");
        assertThat(sql).contains("key_ciphertext");
        assertThat(sql).contains("dek_ciphertext");
        assertThat(sql).contains("tenant_id");
        assertThat(sql).contains("CREATE TABLE obs.llm_usage");
        for (String column : new String[]{
                "logical_model", "actual_model", "thinking_mode", "reasoning_tokens", "price_band",
                "call_mode", "credential_id", "credential_is_platform_default", "upstream_status",
                "repair_retries", "repair_kind", "schema_valid", "cost_guard_triggered",
                "model_config_version", "prompt_cache_hit_tokens", "prompt_cache_miss_tokens", "input_tokens",
                "degrade_reason"
        }) {
            assertThat(sql).contains(column);
        }
        assertThat(sql).contains("CHECK (repair_retries <= 1)");
        assertThat(sql).containsPattern("repair_kind\\s+VARCHAR\\(16\\)");
        assertThat(sql).doesNotContain("credential_last4");
        assertThat(sql).doesNotContain(" key_fingerprint");
        assertThat(sql).doesNotContain("sk-");
    }
}