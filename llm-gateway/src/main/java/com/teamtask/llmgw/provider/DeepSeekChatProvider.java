package com.teamtask.llmgw.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.teamtask.llmgw.config.BaseUrls;
import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.credential.CredentialService;
import com.teamtask.llmgw.credential.ResolvedCredential;
import com.teamtask.llmgw.web.GatewayException;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class DeepSeekChatProvider implements ChatProvider {

    private final DeepSeekTransport transport;
    private final CredentialService credentials;
    private final GatewayProperties properties;
    private final ObjectMapper json;

    public DeepSeekChatProvider(DeepSeekTransport transport, CredentialService credentials,
                                GatewayProperties properties, ObjectMapper json) {
        this.transport = transport;
        this.credentials = credentials;
        this.properties = properties;
        this.json = json;
    }

    @Override
    public ProviderResult complete(ProviderChatRequest request) {
        ResolvedCredential credential = credentials.loadForCall(request.tenantId())
                .orElseThrow(() -> new GatewayException(503, "MODEL_KEY_REVOKED", "没有可用的模型凭证", "KEY_REVOKED", Map.of()));
        BaseUrls.requireAllowed(credential.baseUrl(), properties.getBaseUrlAllowlist());
        String payload = requestBody(request);
        DeepSeekHttpResponse response = transport.exchange(new DeepSeekHttpRequest(
                "POST", URI.create(BaseUrls.chatCompletions(credential.baseUrl())), credential.apiKey(), payload));
        if (response.status() / 100 != 2) {
            throw UpstreamCallException.fromStatus(response.status());
        }
        return parse(response.body());
    }

    public String requestBody(ProviderChatRequest request) {
        try {
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("model", request.actualModel());
            List<Map<String, String>> messages = new ArrayList<>();
            for (ChatMessage message : request.messages()) {
                messages.add(Map.of("role", message.role(), "content", message.content() == null ? "" : message.content()));
            }
            body.put("messages", messages);
            body.put("stream", false);
            if (!request.thinkingEnabled() && request.temperature() != null) {
                body.put("temperature", request.temperature());
            }
            if (request.maxTokens() != null) {
                body.put("max_tokens", request.maxTokens());
            }
            body.put("thinking", Map.of("type", request.thinkingEnabled() ? "enabled" : "disabled"));
            if (request.thinkingEnabled() && request.reasoningEffort() != null) {
                body.put("reasoning_effort", request.reasoningEffort());
            }
            return json.writeValueAsString(body);
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    private ProviderResult parse(String body) {
        try {
            JsonNode root = json.readTree(body);
            String content = root.path("choices").path(0).path("message").path("content").asText("");
            boolean reasoningContent = root.path("choices").path(0).path("message").hasNonNull("reasoning_content");
            String finish = root.path("choices").path(0).path("finish_reason").asText("stop");
            JsonNode usage = root.path("usage");
            int hit = usage.path("prompt_cache_hit_tokens").asInt(0);
            int miss = usage.path("prompt_cache_miss_tokens").asInt(0);
            boolean estimated = false;
            if (hit == 0 && miss == 0 && usage.has("prompt_tokens")) {
                miss = usage.path("prompt_tokens").asInt(0);
                estimated = !usage.has("prompt_cache_hit_tokens");
            }
            int output = usage.path("completion_tokens").asInt(content.length());
            int reasoning = usage.path("completion_tokens_details").path("reasoning_tokens").asInt(0);
            return new ProviderResult(content, finish, hit, miss, output, reasoning, reasoningContent, estimated);
        } catch (Exception ex) {
            throw new GatewayException(502, "ALL_UPSTREAM_FAILED", "无法解析上游响应");
        }
    }
}