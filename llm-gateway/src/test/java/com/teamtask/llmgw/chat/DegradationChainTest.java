package com.teamtask.llmgw.chat;

import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.config.RouteHop;
import com.teamtask.llmgw.config.RoutePlan;
import com.teamtask.llmgw.provider.ProviderResult;
import com.teamtask.llmgw.provider.UpstreamCallException;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class DegradationChainTest {

    private final RouteHop primary = new RouteHop("chat", "deepseek-flash", false, null);
    private final RouteHop fallback = new RouteHop("reasoner", "deepseek-v4-pro", false, null);
    private final RoutePlan plan = new RoutePlan(primary, fallback, 1, 0.3, 100, 1, 1);

    private DegradationChain chain() {
        GatewayProperties properties = new GatewayProperties();
        properties.setRetryBackoffMillis(0);
        return new DegradationChain(properties, millis -> {
        });
    }

    @Test
    void doesNotRetry401or402() {
        for (int status : new int[]{401, 402}) {
            AtomicInteger calls = new AtomicInteger();
            ChainResult result = chain().execute(plan, (hop, attempt) -> {
                calls.incrementAndGet();
                return AttemptResult.fail(hop, UpstreamCallException.fromStatus(status));
            });
            assertThat(calls).hasValue(1);
            assertThat(result.success()).isFalse();
            assertThat(result.attemptCount()).isEqualTo(1);
            assertThat(result.degradeReason()).isEqualTo(status == 401 ? "UPSTREAM_AUTH" : "UPSTREAM_BALANCE");
        }
    }

    @Test
    void retriesOnceThenSwitchesModel() {
        AtomicInteger calls = new AtomicInteger();
        ChainResult result = chain().execute(plan, (hop, attempt) -> {
            int n = calls.incrementAndGet();
            if (n < 3) {
                return AttemptResult.fail(hop, UpstreamCallException.fromStatus(503));
            }
            return AttemptResult.ok(hop, new ProviderResult("ok", "stop", 1, 1, 1, 0, false, false));
        });
        assertThat(calls).hasValue(3);
        assertThat(result.success()).isTrue();
        assertThat(result.degradeReason()).isEqualTo("BACKUP_MODEL");
        assertThat(result.hop().actualModel()).isEqualTo("deepseek-v4-pro");
        assertThat(result.hop().thinkingEnabled()).isFalse();
    }
}