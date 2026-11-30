package com.teamtask.aiassistant.orchestrator;

import com.teamtask.aiassistant.error.AiErrorCode;
import com.teamtask.aiassistant.error.AiException;
import com.teamtask.aiassistant.gateway.GatewayTypes.GatewayCompletion;
import com.teamtask.aiassistant.gateway.GatewayTypes.ModelRequest;
import com.teamtask.aiassistant.gateway.GatewayTypes.StreamListener;
import com.teamtask.aiassistant.gateway.LlmGatewayClient;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

@Component
public class GatewaySessions {

    private static final Logger log = LoggerFactory.getLogger(GatewaySessions.class);
    private final LlmGatewayClient gateway;

    public GatewaySessions(LlmGatewayClient gateway) {
        this.gateway = gateway;
    }

    public GatewayCompletion call(ModelRequest request, Duration total, Duration idle, StreamListener listener) {
        AtomicBoolean cancel = request.cancel();
        AtomicBoolean saw = new AtomicBoolean(false);
        AtomicLong last = new AtomicLong(System.nanoTime());
        AtomicReference<String> timeout = new AtomicReference<>();
        long start = System.nanoTime();
        Thread watchdog = Thread.startVirtualThread(() -> {
            try {
                while (timeout.get() == null && !cancel.get()) {
                    long now = System.nanoTime();
                    if (now - start > total.toNanos()) {
                        timeout.compareAndSet(null, "TIMEOUT_TOTAL");
                        cancel.set(true);
                        return;
                    }
                    if (saw.get() && now - last.get() > idle.toNanos()) {
                        timeout.compareAndSet(null, "TIMEOUT_IDLE");
                        cancel.set(true);
                        return;
                    }
                    Thread.sleep(20);
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        GatewayCompletion completion = null;
        Exception failure = null;
        try {
            completion = gateway.stream(request, new StreamListener() {
                @Override
                public void onDelta(String text) {
                    saw.set(true);
                    last.set(System.nanoTime());
                    listener.onDelta(text);
                }

                @Override
                public void onRepairing() {
                    last.set(System.nanoTime());
                    listener.onRepairing();
                }
            });
        } catch (Exception ex) {
            failure = ex;
        } finally {
            cancel.set(true);
            try {
                watchdog.join(1_000);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }
        if (timeout.get() != null) {
            AiErrorCode code = "TIMEOUT_IDLE".equals(timeout.get()) ? AiErrorCode.TIMEOUT_IDLE : AiErrorCode.TIMEOUT_TOTAL;
            String message = code == AiErrorCode.TIMEOUT_IDLE ? "流式输出空闲超时" : "超过功能硬超时";
            throw new AiException(code, message);
        }
        if (failure instanceof AiException ai) {
            throw ai;
        }
        if (failure != null) {
            log.warn("gateway stream failed: {}", failure.toString());
            throw new AiException(AiErrorCode.UPSTREAM_UNAVAILABLE, "模型网关暂时不可用");
        }
        return completion;
    }
}
