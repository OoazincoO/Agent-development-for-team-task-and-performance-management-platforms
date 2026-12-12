package com.teamtask.llmgw.chat;

import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.config.RouteHop;
import com.teamtask.llmgw.config.RoutePlan;
import com.teamtask.llmgw.provider.ProviderResult;
import com.teamtask.llmgw.provider.UpstreamCallException;
import org.springframework.stereotype.Component;

@Component
public class DegradationChain {

    private final long backoffMillis;
    private final Sleeper sleeper;

    public DegradationChain(GatewayProperties properties, Sleeper sleeper) {
        this.backoffMillis = properties.getRetryBackoffMillis();
        this.sleeper = sleeper;
    }

    public ChainResult execute(RoutePlan plan, ModelCall call) {
        AttemptResult first = call.invoke(plan.primary(), 1);
        if (first.success()) {
            return ChainResult.success(first, 1, null);
        }
        if (!first.retryable()) {
            return ChainResult.failure(first, 1, first.degradeReason());
        }
        if (plan.maxRetries() < 1) {
            return ChainResult.failure(first, 1, "RETRY_EXHAUSTED");
        }
        sleeper.sleep(backoffMillis);
        AttemptResult second = call.invoke(plan.primary(), 2);
        if (second.success()) {
            return ChainResult.success(second, 2, null);
        }
        if (!second.retryable()) {
            return ChainResult.failure(second, 2, second.degradeReason());
        }
        AttemptResult third = call.invoke(plan.fallback(), 3);
        if (third.success()) {
            return ChainResult.success(third, 3, plan.fallbackDegradeReason());
        }
        String reason = third.retryable() ? "RETRY_EXHAUSTED" : third.degradeReason();
        return ChainResult.failure(third, 3, reason);
    }
}

interface ModelCall {
    AttemptResult invoke(RouteHop hop, int attempt);
}

final class AttemptResult {
    private final RouteHop hop;
    private final ProviderResult result;
    private final UpstreamCallException error;

    private AttemptResult(RouteHop hop, ProviderResult result, UpstreamCallException error) {
        this.hop = hop;
        this.result = result;
        this.error = error;
    }

    static AttemptResult ok(RouteHop hop, ProviderResult result) {
        return new AttemptResult(hop, result, null);
    }

    static AttemptResult fail(RouteHop hop, UpstreamCallException error) {
        return new AttemptResult(hop, null, error);
    }

    boolean success() {
        return error == null;
    }

    boolean retryable() {
        return error != null && error.retryable();
    }

    String degradeReason() {
        return error == null ? null : error.degradeReason();
    }

    RouteHop hop() {
        return hop;
    }

    ProviderResult result() {
        return result;
    }

    UpstreamCallException error() {
        return error;
    }
}

final class ChainResult {
    private final boolean success;
    private final AttemptResult attempt;
    private final int attemptCount;
    private final String degradeReason;

    private ChainResult(boolean success, AttemptResult attempt, int attemptCount, String degradeReason) {
        this.success = success;
        this.attempt = attempt;
        this.attemptCount = attemptCount;
        this.degradeReason = degradeReason;
    }

    static ChainResult success(AttemptResult attempt, int attemptCount, String degradeReason) {
        return new ChainResult(true, attempt, attemptCount, degradeReason);
    }

    static ChainResult failure(AttemptResult attempt, int attemptCount, String degradeReason) {
        return new ChainResult(false, attempt, attemptCount, degradeReason);
    }

    boolean success() {
        return success;
    }

    int attemptCount() {
        return attemptCount;
    }

    String degradeReason() {
        return degradeReason;
    }

    RouteHop hop() {
        return attempt.hop();
    }

    ProviderResult result() {
        return attempt.result();
    }

    Integer upstreamStatus() {
        return attempt.error() == null ? null : attempt.error().status();
    }

    UpstreamCallException error() {
        return attempt.error();
    }
}