package com.teamtask.llmgw.health;

import com.teamtask.llmgw.config.GatewayProperties;
import com.teamtask.llmgw.config.RuntimeSettings;
import com.teamtask.llmgw.credential.ModelCredentialRepository;
import com.teamtask.llmgw.provider.ChatProviderResolver;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.stereotype.Component;

@Component
public class GatewayHealthIndicator implements HealthIndicator {

    private final GatewayProperties properties;
    private final RuntimeSettings settings;
    private final ChatProviderResolver providers;
    private final ModelCredentialRepository credentials;

    public GatewayHealthIndicator(GatewayProperties properties, RuntimeSettings settings, ChatProviderResolver providers,
                                  ModelCredentialRepository credentials) {
        this.properties = properties;
        this.settings = settings;
        this.providers = providers;
        this.credentials = credentials;
    }

    @Override
    public Health health() {
        return Health.up()
                .withDetail("upstream", properties.getUpstream())
                .withDetail("callMode", providers.usageCallMode())
                .withDetail("modelConfigVersion", settings.version())
                .withDetail("platformCredential", credentials.findPlatformDefault().isPresent())
                .build();
    }
}