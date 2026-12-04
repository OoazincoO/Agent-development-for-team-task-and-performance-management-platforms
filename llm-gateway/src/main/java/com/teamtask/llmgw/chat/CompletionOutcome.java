package com.teamtask.llmgw.chat;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record CompletionOutcome(
        String requestId,
        String content,
        String logicalModel,
        String modelFinalHeader,
        String degradeReason,
        String callMode,
        int configVersion,
        int repairRetries,
        boolean streamRepairing,
        int cacheHitTokens,
        int cacheMissTokens,
        int outputTokens
) {
    public boolean degraded() {
        return degradeReason != null;
    }

    public String degradeTier() {
        if (degradeReason == null) {
            return "NONE";
        }
        if ("FAST_MODEL".equals(degradeReason) || "BACKUP_MODEL".equals(degradeReason)) {
            return degradeReason;
        }
        return "RULE_TEMPLATE";
    }

    public Map<String, Object> body() {
        Map<String, Object> usage = new LinkedHashMap<>();
        usage.put("prompt_tokens", cacheHitTokens + cacheMissTokens);
        usage.put("completion_tokens", outputTokens);
        usage.put("prompt_cache_hit_tokens", cacheHitTokens);
        usage.put("prompt_cache_miss_tokens", cacheMissTokens);
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("role", "assistant");
        message.put("content", content);
        Map<String, Object> choice = new LinkedHashMap<>();
        choice.put("index", 0);
        choice.put("message", message);
        choice.put("finish_reason", "stop");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("id", "chatcmpl-" + requestId);
        body.put("object", "chat.completion");
        body.put("model", logicalModel);
        body.put("choices", List.of(choice));
        body.put("usage", usage);
        return body;
    }
}