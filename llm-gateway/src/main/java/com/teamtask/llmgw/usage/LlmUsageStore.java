package com.teamtask.llmgw.usage;

import java.util.List;
import java.util.Optional;

public interface LlmUsageStore {

    void insert(LlmUsageRecord record);

    List<LlmUsageRecord> findAll();

    default Optional<LlmUsageRecord> findByRequestId(String gatewayRequestId) {
        return findAll().stream().filter(row -> row.gatewayRequestId().equals(gatewayRequestId)).findFirst();
    }
}
