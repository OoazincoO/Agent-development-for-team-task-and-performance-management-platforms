package com.teamtask.llmgw.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;

@Component
public class RoutingConfigLoader {

    private final ObjectMapper yaml = new ObjectMapper(new YAMLFactory());
    private final ResourceLoader resourceLoader;
    private final GatewayProperties properties;

    public RoutingConfigLoader(ResourceLoader resourceLoader, GatewayProperties properties) {
        this.resourceLoader = resourceLoader;
        this.properties = properties;
    }

    public RoutingDocument loadDefault() {
        Resource resource = resourceLoader.getResource(properties.getRoutingLocation());
        try (InputStream in = resource.getInputStream()) {
            return parse(in);
        } catch (IOException ex) {
            throw new UncheckedIOException("无法读取路由配置 " + properties.getRoutingLocation(), ex);
        }
    }

    public RoutingDocument parse(String yamlText) {
        try {
            return validate(yaml.readValue(yamlText, RoutingDocument.class));
        } catch (IOException ex) {
            throw new InvalidRoutingConfigException("路由配置不是合法 YAML");
        }
    }

    public RoutingDocument parse(InputStream in) {
        try {
            return validate(yaml.readValue(in, RoutingDocument.class));
        } catch (IOException ex) {
            throw new InvalidRoutingConfigException("路由配置不是合法 YAML");
        }
    }

    RoutingDocument validate(RoutingDocument document) {
        if (document == null || document.tiers() == null || document.features() == null) {
            throw new InvalidRoutingConfigException("路由配置缺少 tiers 或 features");
        }
        if (document.provider() != null && !"deepseek".equals(document.provider())) {
            throw new InvalidRoutingConfigException("本期 provider 只能是 deepseek");
        }
        if (document.maxRetries() > 1) {
            throw new InvalidRoutingConfigException("retry.max_attempts 不能大于 1");
        }
        if (document.baseUrlAllowlist() != null) {
            for (String url : document.baseUrlAllowlist()) {
                BaseUrls.requireAllowed(url, properties.getBaseUrlAllowlist());
            }
        }
        TierDefinition chat = document.tiers().get(Models.CHAT);
        TierDefinition reasoner = document.tiers().get(Models.REASONER);
        if (chat == null || reasoner == null) {
            throw new InvalidRoutingConfigException("必须配置 chat 与 reasoner 两个逻辑档位");
        }
        if (chat.thinking()) {
            throw new InvalidRoutingConfigException("对话模型必须关闭思考");
        }
        if (!reasoner.thinking()) {
            throw new InvalidRoutingConfigException("推理模型必须开启思考");
        }
        requireAllowlisted(document, chat.model());
        requireAllowlisted(document, reasoner.model());
        for (var entry : document.features().entrySet()) {
            FeatureRoute feature = entry.getValue();
            if (feature.repairLimit() > 1) {
                throw new InvalidRoutingConfigException(
                        entry.getKey() + " 的 repair_retries=" + feature.repairLimit() + "，网关拒绝加载（上限为 1）");
            }
            if (feature.repairLimit() < 0) {
                throw new InvalidRoutingConfigException(entry.getKey() + " 的 repair_retries 不能为负");
            }
            if (feature.tier() != null && !document.tiers().containsKey(feature.tier())) {
                throw new InvalidRoutingConfigException(entry.getKey() + " 指向未知档位 " + feature.tier());
            }
            if (feature.fallbackModel() != null) {
                requireAllowlisted(document, feature.fallbackModel());
            }
        }
        return document;
    }

    private static void requireAllowlisted(RoutingDocument document, String model) {
        if (document.modelAllowlist() == null || !document.modelAllowlist().contains(model)) {
            throw new InvalidRoutingConfigException("型号不在 model_allowlist 中: " + model);
        }
    }
}
