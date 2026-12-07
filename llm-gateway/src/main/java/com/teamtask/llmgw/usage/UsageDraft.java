package com.teamtask.llmgw.usage;

import java.math.BigDecimal;
import java.time.Instant;

public final class UsageDraft {

    private String gatewayRequestId;
    private long tenantId;
    private Long deptId;
    private Long userId;
    private String traceId;
    private String feature;
    private String promptId;
    private String promptVersion;
    private String modelRequested;
    private String modelFinal;
    private String logicalModel;
    private String actualModel;
    private String thinkingMode;
    private int modelConfigVersion;
    private Long credentialId;
    private Boolean credentialIsPlatformDefault;
    private String callMode = "MOCK";
    private Integer upstreamStatus;
    private String priceBand;
    private String triggerType = "USER";
    private String userAction;
    private String quotaPool = "MANUAL";
    private int attemptCount = 1;
    private int promptCacheHitTokens;
    private int promptCacheMissTokens;
    private int outputTokens;
    private Integer reasoningTokens;
    private boolean reasoningContentReturned;
    private int repairRetries;
    private String repairKind;
    private Boolean schemaValid;
    private boolean streamRepairing;
    private boolean costGuardTriggered;
    private boolean tokenEstimated;
    private boolean cacheable = true;
    private boolean cacheHit;
    private boolean degraded;
    private String degradeReason;
    private BigDecimal cost = BigDecimal.ZERO;
    private int durationMs;
    private String status = "OK";
    private String errorCode;
    private String inputHash;
    private Instant startedAt = Instant.now();

    public UsageDraft request(String gatewayRequestId, long tenantId, Long deptId, Long userId, String traceId, String feature) {
        this.gatewayRequestId = gatewayRequestId;
        this.tenantId = tenantId;
        this.deptId = deptId;
        this.userId = userId;
        this.traceId = traceId;
        this.feature = feature;
        return this;
    }

    public UsageDraft prompt(String promptId, String promptVersion) {
        this.promptId = promptId;
        this.promptVersion = promptVersion;
        return this;
    }

    public UsageDraft models(String requested, String logical, String actual, String thinkingMode, int configVersion) {
        this.modelRequested = requested;
        this.logicalModel = logical;
        this.actualModel = actual;
        this.thinkingMode = thinkingMode;
        this.modelConfigVersion = configVersion;
        this.modelFinal = logical;
        return this;
    }

    public UsageDraft credential(Long id, Boolean platformDefault) {
        this.credentialId = id;
        this.credentialIsPlatformDefault = platformDefault;
        return this;
    }

    public UsageDraft call(String callMode, String priceBand, String triggerType, String userAction, String quotaPool) {
        this.callMode = callMode;
        this.priceBand = priceBand;
        this.triggerType = triggerType;
        this.userAction = userAction;
        this.quotaPool = quotaPool;
        return this;
    }

    public UsageDraft tokens(int hit, int miss, int output, Integer reasoning, boolean reasoningContent, boolean estimated) {
        this.promptCacheHitTokens = hit;
        this.promptCacheMissTokens = miss;
        this.outputTokens = output;
        this.reasoningTokens = reasoning;
        this.reasoningContentReturned = reasoningContent;
        this.tokenEstimated = estimated;
        return this;
    }

    public UsageDraft repair(int retries, String kind, Boolean schemaValid, boolean streamRepairing) {
        this.repairRetries = retries;
        this.repairKind = kind;
        this.schemaValid = schemaValid;
        this.streamRepairing = streamRepairing;
        return this;
    }

    public UsageDraft outcome(int attempts, boolean cacheable, boolean degraded, String degradeReason,
                              Integer upstreamStatus, BigDecimal cost, String status, String errorCode,
                              String inputHash, int durationMs, Instant startedAt) {
        this.attemptCount = attempts;
        this.cacheable = cacheable;
        this.degraded = degraded;
        this.degradeReason = degradeReason;
        this.upstreamStatus = upstreamStatus;
        this.cost = cost == null ? BigDecimal.ZERO : cost;
        this.status = status;
        this.errorCode = errorCode;
        this.inputHash = inputHash;
        this.durationMs = durationMs;
        this.startedAt = startedAt;
        return this;
    }

    public LlmUsageRecord build() {
        int input = promptCacheHitTokens + promptCacheMissTokens;
        if (repairRetries > 1) {
            throw new IllegalStateException("repair_retries must be <= 1");
        }
        return new LlmUsageRecord(
                gatewayRequestId, tenantId, deptId, userId, traceId, feature, promptId, promptVersion,
                modelRequested, modelFinal, logicalModel, actualModel, thinkingMode, modelConfigVersion,
                credentialId, credentialIsPlatformDefault, callMode, upstreamStatus, priceBand, triggerType,
                userAction, quotaPool, attemptCount, input, promptCacheHitTokens, promptCacheMissTokens,
                outputTokens, reasoningTokens, reasoningContentReturned, repairRetries, repairKind, schemaValid,
                streamRepairing, costGuardTriggered, tokenEstimated, cacheable, cacheHit, degraded, degradeReason,
                cost, durationMs, status, errorCode, inputHash, startedAt);
    }
}
