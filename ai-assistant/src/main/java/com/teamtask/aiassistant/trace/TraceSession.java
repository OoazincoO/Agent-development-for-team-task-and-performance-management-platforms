package com.teamtask.aiassistant.trace;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

public final class TraceSession {

    public record Span(
            String spanId,
            String name,
            String spanType,
            String toolName,
            String argsHash,
            Integer httpStatus,
            Integer rows,
            String status,
            String errorCode,
            int durationMs,
            String gatewayRequestId,
            String model,
            Integer inputTokens,
            Integer outputTokens,
            BigDecimal cost,
            Boolean cacheHit
    ) {
    }

    private final List<Span> spans = new ArrayList<>();
    private boolean suspect;
    private int toolCalls;
    private int llmCalls;
    private int repairRetries;
    private String repairKind;
    private String degradeReason;
    private String degradeLevel;
    private boolean degraded;
    private boolean simplifiedFlag;
    private String modelRequested;
    private String modelFinal;
    private String logicalModel;
    private Integer modelConfigVersion;
    private String promptId;
    private String promptVersion;
    private Long bizTaskId;
    private int inputTokens;
    private int outputTokens;
    private int cacheHitTokens;
    private int cacheMissTokens;
    private BigDecimal cost = BigDecimal.ZERO;
    private String inputHash;
    private Integer ttftMs;
    private String status = "RUNNING";
    private String errorCode;
    private String timeoutKind;
    private Long draftId;
    private String outcome = "PENDING";
    private java.math.BigDecimal editRatio;
    private boolean replay;

    public synchronized void span(Span span) {
        spans.add(span);
    }

    public List<Span> spans() {
        return List.copyOf(spans);
    }

    public void suspect(boolean value) {
        this.suspect = value;
    }

    public boolean suspect() {
        return suspect;
    }

    public void toolCall() {
        toolCalls++;
    }

    public int toolCalls() {
        return toolCalls;
    }

    public void llmCall() {
        llmCalls++;
    }

    public int llmCalls() {
        return llmCalls;
    }

    public void repair(int retries, String kind) {
        this.repairRetries = retries;
        this.repairKind = kind;
    }

    public int repairRetries() {
        return repairRetries;
    }

    public String repairKind() {
        return repairKind;
    }

    public void degrade(String reason, String level, boolean simplified) {
        this.degradeReason = reason;
        this.degradeLevel = level;
        this.degraded = reason != null && !reason.isBlank();
        this.simplifiedFlag = simplified;
    }

    public String degradeReason() {
        return degradeReason;
    }

    public String degradeLevel() {
        return degradeLevel;
    }

    public boolean degraded() {
        return degraded;
    }

    public boolean simplifiedFlag() {
        return simplifiedFlag;
    }

    public void models(String requested, String fin, String logical, Integer configVersion) {
        this.modelRequested = requested;
        this.modelFinal = fin;
        this.logicalModel = logical;
        this.modelConfigVersion = configVersion;
    }

    public String modelRequested() {
        return modelRequested;
    }

    public String modelFinal() {
        return modelFinal;
    }

    public String logicalModel() {
        return logicalModel;
    }

    public Integer modelConfigVersion() {
        return modelConfigVersion;
    }

    public void prompt(String id, String version) {
        this.promptId = id;
        this.promptVersion = version;
    }

    public String promptId() {
        return promptId;
    }

    public String promptVersion() {
        return promptVersion;
    }

    public void bizTask(Long id) {
        this.bizTaskId = id;
    }

    public Long bizTaskId() {
        return bizTaskId;
    }

    public void usage(int input, int output, int hit, int miss, BigDecimal callCost) {
        this.inputTokens += input;
        this.outputTokens += output;
        this.cacheHitTokens += hit;
        this.cacheMissTokens += miss;
        if (callCost != null) {
            this.cost = this.cost.add(callCost);
        }
    }

    public int inputTokens() {
        return inputTokens;
    }

    public int outputTokens() {
        return outputTokens;
    }

    public int cacheHitTokens() {
        return cacheHitTokens;
    }

    public int cacheMissTokens() {
        return cacheMissTokens;
    }

    public BigDecimal cost() {
        return cost;
    }

    public void inputHash(String hash) {
        this.inputHash = hash;
    }

    public String inputHash() {
        return inputHash;
    }

    public void ttft(Integer ms) {
        if (this.ttftMs == null) {
            this.ttftMs = ms;
        }
    }

    public Integer ttftMs() {
        return ttftMs;
    }

    public void finish(String status, String errorCode, String timeoutKind, Long draftId, String outcome, BigDecimal editRatio) {
        this.status = status;
        this.errorCode = errorCode;
        this.timeoutKind = timeoutKind;
        this.draftId = draftId;
        this.outcome = outcome;
        this.editRatio = editRatio;
    }

    public String status() {
        return status;
    }

    public String errorCode() {
        return errorCode;
    }

    public String timeoutKind() {
        return timeoutKind;
    }

    public Long draftId() {
        return draftId;
    }

    public String outcome() {
        return outcome;
    }

    public BigDecimal editRatio() {
        return editRatio;
    }

    public void replay(boolean replay) {
        this.replay = replay;
    }

    public boolean replay() {
        return replay;
    }
}
