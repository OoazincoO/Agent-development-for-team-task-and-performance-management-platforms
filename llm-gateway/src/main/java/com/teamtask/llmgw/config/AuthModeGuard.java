package com.teamtask.llmgw.config;

import java.util.Arrays;
import java.util.Locale;

public final class AuthModeGuard {

    private AuthModeGuard() {
    }

    public static void verify(String[] activeProfiles, String authMode) {
        String mode = authMode == null ? "" : authMode.trim();
        if (mode.isEmpty()) {
            throw new IllegalStateException(
                    "必须显式配置 llmgw.auth-mode（或环境变量 LLM_GATEWAY_AUTH_MODE）。未配置时不能启动。");
        }
        boolean dev = "dev".equalsIgnoreCase(mode);
        boolean localOrTest = Arrays.stream(activeProfiles == null ? new String[0] : activeProfiles)
                .map(profile -> profile.toLowerCase(Locale.ROOT))
                .anyMatch(profile -> profile.equals("local") || profile.equals("test"));
        if (dev && !localOrTest) {
            throw new IllegalStateException(
                    "auth-mode=dev 只能在 local 或 test profile 下启动，当前 profiles="
                            + Arrays.toString(activeProfiles)
                            + "。生产或默认 profile 请配置正式鉴权，不要使用 dev。");
        }
    }
}