package com.teamtask.llmgw.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.DefaultResourceLoader;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoutingConfigLoaderTest {

    private final RoutingConfigLoader loader = new RoutingConfigLoader(new DefaultResourceLoader(), new GatewayProperties());

    @Test
    void loadsFactoryRouting() {
        RoutingDocument document = loader.loadDefault();
        assertThat(document.version()).isEqualTo("routing@v2");
        assertThat(document.tiers().get(Models.CHAT).model()).isEqualTo("deepseek-flash");
        assertThat(document.tiers().get(Models.CHAT).thinking()).isFalse();
        assertThat(document.tiers().get(Models.REASONER).thinking()).isTrue();
        assertThat(document.features().get("DECOMPOSE").repairLimit()).isEqualTo(1);
        assertThat(document.features().get("EFFICIENCY_REPORT").tier()).isEqualTo(Models.REASONER);
    }

    @Test
    void refusesRepairRetriesAboveOne() {
        assertThatThrownBy(() -> loader.parse(sample("DECOMPOSE: {tier: chat, repair_retries: 2}")))
                .isInstanceOf(InvalidRoutingConfigException.class)
                .hasMessageContaining("repair_retries");
    }

    @Test
    void refusesChatThinkingEnabled() {
        String yaml = """
                version: bad
                provider: deepseek
                base_url_allowlist: ["https://api.deepseek.com"]
                model_allowlist: [deepseek-flash, deepseek-v4-pro]
                tiers:
                  chat: {model: deepseek-flash, thinking: true}
                  reasoner: {model: deepseek-v4-pro, thinking: true, reasoning_effort: high}
                features:
                  DECOMPOSE: {tier: chat, repair_retries: 1}
                """;
        assertThatThrownBy(() -> loader.parse(yaml))
                .isInstanceOf(InvalidRoutingConfigException.class)
                .hasMessageContaining("对话模型必须关闭思考");
    }

    private static String sample(String feature) {
        return """
                version: bad
                provider: deepseek
                base_url_allowlist: ["https://api.deepseek.com"]
                model_allowlist: [deepseek-flash, deepseek-v4-pro]
                tiers:
                  chat: {model: deepseek-flash, thinking: false}
                  reasoner: {model: deepseek-v4-pro, thinking: true, reasoning_effort: high}
                features:
                  %s
                """.formatted(feature);
    }
}