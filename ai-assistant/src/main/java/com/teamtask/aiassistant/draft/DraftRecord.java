package com.teamtask.aiassistant.draft;

import com.fasterxml.jackson.databind.JsonNode;
import java.math.BigDecimal;
import java.time.OffsetDateTime;

public record DraftRecord(
        long tenantId,
        long id,
        String feature,
        long ownerId,
        String targetType,
        Long targetId,
        JsonNode sealedContent,
        String schemaVer,
        String promptVersion,
        String model,
        String traceId,
        String status,
        String idempotencyKey,
        int idempotencyVersion,
        JsonNode appliedRefs,
        BigDecimal editRatio,
        JsonNode editDetail,
        int repairRetries,
        String degradeReason,
        JsonNode warnings,
        int version,
        OffsetDateTime createdAt,
        OffsetDateTime decidedAt,
        OffsetDateTime expiresAt
) {
}
