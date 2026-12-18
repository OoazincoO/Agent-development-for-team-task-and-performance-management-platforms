package com.teamtask.llmgw.web;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.teamtask.llmgw.config.Models;
import com.teamtask.llmgw.config.RuntimeSettings;
import com.teamtask.llmgw.config.TierDefinition;
import com.teamtask.llmgw.credential.CredentialService;
import com.teamtask.llmgw.credential.CredentialWriteScope;
import com.teamtask.llmgw.provider.ChatProviderResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/admin/v1/model-settings")
public class ModelSettingsController {

    private final CallerResolver callers;
    private final CredentialService credentials;
    private final RuntimeSettings settings;
    private final ChatProviderResolver providers;

    public ModelSettingsController(CallerResolver callers, CredentialService credentials, RuntimeSettings settings,
                                   ChatProviderResolver providers) {
        this.callers = callers;
        this.credentials = credentials;
        this.settings = settings;
        this.providers = providers;
    }

    @GetMapping
    public Map<String, Object> current(HttpServletRequest request) {
        callers.requirePlatformAdmin(request);
        Map<String, Object> tiers = new LinkedHashMap<>();
        settings.document().tiers().forEach((name, tier) -> tiers.put(name, Map.of(
                "model", tier.model(),
                "thinking", tier.thinking())));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model_config_version", settings.version());
        body.put("routing_version", settings.document().version());
        body.put("tiers", tiers);
        body.put("call_mode", providers.usageCallMode());
        body.put("base_url_allowlist", settings.document().baseUrlAllowlist());
        return body;
    }

    @GetMapping("/credential")
    public Map<String, Object> credential(HttpServletRequest request) {
        callers.requirePlatformAdmin(request);
        return credentials.platformView();
    }

    @PutMapping("/credential")
    public Map<String, Object> saveCredential(@RequestBody CredentialBody body, HttpServletRequest request) {
        callers.requirePlatformAdmin(request);
        if (request.getParameter("tenant_id") != null) {
            throw new GatewayException(400, "CREDENTIAL_SCOPE_NOT_ALLOWED", "只能写入平台默认 Key");
        }
        CredentialWriteScope.requirePlatformDefault(body.tenantId(), body.scope());
        CredentialWriteScope.requirePlatformDefault(null, request.getParameter("scope"));
        if (body.apiKey() == null || body.apiKey().isBlank()) {
            throw new GatewayException(400, "CREDENTIAL_REJECTED", "API Key 不能为空");
        }
        long actorUserId = callers.requireActorUserId(request);
        long actorTenantId = callers.requireActorTenantId(request);
        return credentials.save(null, body.baseUrl(), body.apiKey(), actorUserId, actorTenantId);
    }

    @PostMapping("/credential/revoke")
    public Map<String, Object> revoke(HttpServletRequest request) {
        callers.requirePlatformAdmin(request);
        return credentials.revokePlatform(callers.requireActorUserId(request), callers.requireActorTenantId(request));
    }

    @PutMapping("/tiers/{tier}")
    public Map<String, Object> updateTier(@PathVariable String tier, @RequestBody TierBody body, HttpServletRequest request) {
        callers.requirePlatformAdmin(request);
        if (!Models.CHAT.equals(tier) && !Models.REASONER.equals(tier)) {
            throw new GatewayException(404, "UNKNOWN_TIER", "未知逻辑档位");
        }
        int version = settings.updateTierModel(tier, body.model(), 0L);
        TierDefinition updated = settings.document().tiers().get(tier);
        return Map.of(
                "tier", tier,
                "model", updated.model(),
                "thinking", updated.thinking(),
                "model_config_version", version);
    }
}

@JsonIgnoreProperties(ignoreUnknown = true)
record CredentialBody(
        @JsonProperty("tenant_id") Long tenantId,
        @JsonProperty("scope") String scope,
        @JsonProperty("base_url") String baseUrl,
        @JsonProperty("api_key") String apiKey,
        @JsonProperty("updated_by") Long updatedBy
) {
}

@JsonIgnoreProperties(ignoreUnknown = true)
record TierBody(String model) {
}