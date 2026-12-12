package com.teamtask.aiassistant.gateway;

import com.teamtask.aiassistant.security.DelegationToken;
import java.math.BigDecimal;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

public final class GatewayTypes {

    private GatewayTypes() {
    }

    public record Violation(String code, String path) {
    }

    public record ModelRequest(
            String feature,
            String logicalModel,
            String schemaId,
            String promptVersion,
            String system,
            String user,
            int untrustedBlocks,
            Long bizTaskId,
            DelegationToken token,
            String traceId,
            String scenario,
            double temperature,
            int maxTokens,
            AtomicBoolean cancel
    ) {
    }

    public record RepairRequest(
            String gatewayRequestId,
            String traceId,
            String feature,
            List<Violation> violations,
            DelegationToken token,
            String promptVersion,
            String scenario,
            java.time.Duration callTimeout
    ) {
    }

    public record GatewayCompletion(
            String content,
            boolean schemaValid,
            int repairRetries,
            String repairKind,
            String degradeReason,
            String degradeTier,
            String logicalModel,
            int modelConfigVersion,
            String gatewayRequestId,
            int cacheHitTokens,
            int cacheMissTokens,
            int outputTokens,
            BigDecimal cost,
            boolean cacheHit,
            boolean repairingSeen,
            Integer ttftMs,
            boolean replay
    ) {
        public boolean ruleTemplate() {
            return "RULE_TEMPLATE".equals(degradeTier) || LogicalModels.RULE.equals(logicalModel);
        }

        public boolean showSimplified() {
            return "FAST_MODEL".equals(degradeTier) || "RULE_TEMPLATE".equals(degradeTier);
        }
    }

    public interface StreamListener {
        void onDelta(String text);

        void onRepairing();
    }
}
