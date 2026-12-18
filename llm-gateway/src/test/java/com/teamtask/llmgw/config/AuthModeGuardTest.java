package com.teamtask.llmgw.config;

import com.teamtask.llmgw.LlmGatewayApplication;
import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.context.ConfigurableApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AuthModeGuardTest {

    @Test
    void rejectsDevOutsideLocalAndTest() {
        assertThatThrownBy(() -> AuthModeGuard.verify(new String[0], "dev"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("local");
        assertThatThrownBy(() -> AuthModeGuard.verify(new String[]{"prod"}, "dev"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("auth-mode=dev");
        assertThatThrownBy(() -> AuthModeGuard.verify(new String[]{"postgres"}, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("显式配置");
    }

    @Test
    void allowsDevOnLocalOrTest() {
        AuthModeGuard.verify(new String[]{"local"}, "dev");
        AuthModeGuard.verify(new String[]{"test"}, "DEV");
        AuthModeGuard.verify(new String[]{"prod", "test"}, "dev");
    }

    @Test
    void defaultAndProdProfilesFailToStartInDevMode() {
        assertThatThrownBy(() -> start(null, "dev")).rootCause().hasMessageContaining("auth-mode=dev");
        assertThatThrownBy(() -> start("prod", "dev")).rootCause().hasMessageContaining("auth-mode=dev");
        assertThatThrownBy(() -> start(null, "")).rootCause().hasMessageContaining("显式配置");
    }

    @Test
    void localAndTestProfilesStartInDevMode() {
        try (ConfigurableApplicationContext local = start("local", "dev")) {
            assertThat(local.isRunning()).isTrue();
        }
        try (ConfigurableApplicationContext test = start("test", "dev")) {
            assertThat(test.isRunning()).isTrue();
        }
    }

    private static ConfigurableApplicationContext start(String profile, String authMode) {
        SpringApplication application = new SpringApplication(LlmGatewayApplication.class);
        application.setWebApplicationType(WebApplicationType.NONE);
        if (profile != null) {
            application.setAdditionalProfiles(profile);
        }
        return application.run("--llmgw.auth-mode=" + authMode);
    }
}