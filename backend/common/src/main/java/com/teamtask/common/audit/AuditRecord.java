package com.teamtask.common.audit;

import java.util.Map;

public record AuditRecord(
        long tenantId,
        Long actorUserId,
        String action,
        String resourceType,
        String resourceId,
        String result,
        String dataScope,
        Map<String, Object> detail,
        Long confirmedBy
) {

    public AuditRecord {
        detail = detail == null ? Map.of() : Map.copyOf(detail);
    }
}
