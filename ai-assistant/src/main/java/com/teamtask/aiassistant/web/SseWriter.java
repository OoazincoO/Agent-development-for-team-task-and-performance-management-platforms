package com.teamtask.aiassistant.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

public final class SseWriter {

    private final SseEmitter emitter;
    private final ObjectMapper mapper;
    private final Object lock = new Object();
    private boolean finished;

    public SseWriter(SseEmitter emitter, ObjectMapper mapper) {
        this.emitter = emitter;
        this.mapper = mapper;
    }

    public void status(Map<String, Object> data) {
        send("status", data);
    }

    public void repairing() {
        send("status", Map.of("status", "repairing"));
    }

    public void item(Map<String, Object> data) {
        send("item", data);
    }

    public void done(Map<String, Object> data) {
        send("done", data);
        finish();
    }

    public void error(String code, String message, String traceId) {
        send("error", Map.of("code", code, "message", message, "traceId", traceId));
        finish();
    }

    private void send(String name, Map<String, Object> data) {
        synchronized (lock) {
            if (finished) {
                return;
            }
            try {
                emitter.send(SseEmitter.event().name(name).data(mapper.writeValueAsString(data)));
            } catch (Exception ex) {
                finished = true;
                emitter.completeWithError(ex);
            }
        }
    }

    private void finish() {
        synchronized (lock) {
            if (finished) {
                return;
            }
            finished = true;
            emitter.complete();
        }
    }
}
