package com.teamtask.common.outbox;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record OutboxRecord(
        long tenantId,
        String aggregateType,
        long aggregateId,
        String eventType,
        Map<String, Object> payload,
        String traceparent
) {

    public OutboxRecord {
        payload = payload == null
                ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }
}
