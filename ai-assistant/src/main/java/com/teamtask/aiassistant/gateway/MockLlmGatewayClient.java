package com.teamtask.aiassistant.gateway;

import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.gateway.GatewayTypes.GatewayCompletion;
import com.teamtask.aiassistant.gateway.GatewayTypes.ModelRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.RepairRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.StreamListener;
import com.teamtask.aiassistant.support.Ids;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "ai.gateway.mode", havingValue = "mock", matchIfMissing = true)
public class MockLlmGatewayClient implements LlmGatewayClient {

    private final AtomicInteger streams = new AtomicInteger();

    public int streams() {
        return streams.get();
    }

    @Override
    public GatewayCompletion stream(ModelRequest request, StreamListener listener) {
        streams.incrementAndGet();
        String scenario = request.scenario() == null ? "ok" : request.scenario();
        return switch (scenario) {
            case "idle-timeout" -> {
                listener.onDelta(" ");
                waitUntil(request);
                yield ok(request, "{}", 0, null, false);
            }
            case "total-timeout" -> {
                waitUntil(request);
                yield ok(request, "{}", 0, null, false);
            }
            case "schema-repairing" -> {
                listener.onDelta("{\"needMoreInfo\":false,\"subtasks\":[{\"index\":0,\"title\":\"坏的依赖\",\"estimateHours\":1,\"priority\":\"P2\",\"dependsOn\":[1],\"acceptance\":\"待验收\"}");
                listener.onRepairing();
                String fixed = "DECOMPOSE".equals(request.feature()) ? SampleOutputs.decomposeOk() : SampleOutputs.dailyOk();
                yield ok(request, fixed, 1, "SCHEMA", true);
            }
            case "repair-business", "repair-exhausted", "slow-tool-and-repair" -> speak(listener, request,
                    "DECOMPOSE".equals(request.feature()) ? SampleOutputs.decomposeCycle() : SampleOutputs.dailyUngrounded(),
                    0, null, false);
            case "degrade-quota" -> degraded(request, "QUOTA_100", "RULE_TEMPLATE");
            case "degrade-unavailable" -> degraded(request, "MODEL_UNAVAILABLE", "RULE_TEMPLATE");
            case "ungrounded" -> speak(listener, request, SampleOutputs.dailyUngrounded(), 0, null, false);
            default -> speak(listener, request,
                    "DAILY_REPORT".equals(request.feature()) ? SampleOutputs.dailyOk() : SampleOutputs.decomposeOk(),
                    0, null, false);
        };
    }

    @Override
    public GatewayCompletion repair(RepairRequest request) {
        if ("repair-exhausted".equals(request.scenario())) {
            throw new AiException(AiErrorCode.SCHEMA_INVALID, "修复次数已用完，请手动处理");
        }
        if ("slow-tool-and-repair".equals(request.scenario())) {
            try {
                Thread.sleep(5_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AiException(AiErrorCode.TIMEOUT_TOTAL, "生成超时，请稍后重试或手动处理");
            }
        }
        String content = "DAILY_REPORT".equals(request.feature()) ? SampleOutputs.dailyOk() : SampleOutputs.decomposeOk();
        return new GatewayCompletion(
                content, true, 1, "BUSINESS_RULE", null, "NONE", LogicalModels.CHAT,
                1, request.gatewayRequestId(), 12, 20, 40, new BigDecimal("0.010000"),
                false, false, null, false);
    }

    private static GatewayCompletion speak(StreamListener listener, ModelRequest request, String content,
                                           int repairs, String kind, boolean repairing) {
        int step = Math.max(1, content.length() / 4);
        for (int i = 0; i < content.length() && !request.cancel().get(); i += step) {
            listener.onDelta(content.substring(i, Math.min(content.length(), i + step)));
        }
        return ok(request, content, repairs, kind, repairing);
    }

    private static GatewayCompletion ok(ModelRequest request, String content, int repairs, String kind, boolean repairing) {
        return new GatewayCompletion(
                content, true, repairs, kind, null, "NONE", LogicalModels.CHAT,
                1, Ids.ulid(), 8, 24, 30, new BigDecimal("0.012000"),
                false, repairing, 20, false);
    }

    private static GatewayCompletion degraded(ModelRequest request, String reason, String tier) {
        return new GatewayCompletion(
                "", true, 0, null, reason, tier, LogicalModels.RULE,
                1, Ids.ulid(), 0, 0, 0, BigDecimal.ZERO,
                false, false, null, false);
    }

    private static void waitUntil(ModelRequest request) {
        long end = System.nanoTime() + 30_000_000_000L;
        while (!request.cancel().get() && System.nanoTime() < end) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }
}
