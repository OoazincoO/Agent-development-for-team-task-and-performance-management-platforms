package com.teamtask.aiassistant.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ai")
public class AiProperties {

    private final Security security = new Security();
    private String draftKey;
    private final Gateway gateway = new Gateway();
    private final Business business = new Business();
    private final Obo obo = new Obo();
    private final Job job = new Job();
    private final Timeout timeout = new Timeout();
    private final Prompt prompt = new Prompt();

    public Security getSecurity() {
        return security;
    }

    public String getDraftKey() {
        return draftKey;
    }

    public void setDraftKey(String draftKey) {
        this.draftKey = draftKey;
    }

    public Gateway getGateway() {
        return gateway;
    }

    public Business getBusiness() {
        return business;
    }

    public Obo getObo() {
        return obo;
    }

    public Job getJob() {
        return job;
    }

    public Timeout getTimeout() {
        return timeout;
    }

    public Prompt getPrompt() {
        return prompt;
    }

    public boolean mockHooksEnabled() {
        return "mock".equalsIgnoreCase(gateway.getMode()) || "mock".equalsIgnoreCase(business.getMode());
    }

    public static class Security {
        private String mode = "hmac";
        private String hmacSecret;
        private final Jwt jwt = new Jwt();

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getHmacSecret() {
            return hmacSecret;
        }

        public void setHmacSecret(String hmacSecret) {
            this.hmacSecret = hmacSecret;
        }

        public Jwt getJwt() {
            return jwt;
        }
    }

    public static class Jwt {
        private String issuer = "teamtask";
        private String publicKeyPath = "";

        public String getIssuer() {
            return issuer;
        }

        public void setIssuer(String issuer) {
            this.issuer = issuer;
        }

        public String getPublicKeyPath() {
            return publicKeyPath;
        }

        public void setPublicKeyPath(String publicKeyPath) {
            this.publicKeyPath = publicKeyPath;
        }
    }

    public static class Obo {
        private String tokenExchangeUrl = "";

        public String getTokenExchangeUrl() {
            return tokenExchangeUrl;
        }

        public void setTokenExchangeUrl(String tokenExchangeUrl) {
            this.tokenExchangeUrl = tokenExchangeUrl;
        }
    }

    public static class Job {
        private boolean enabled;
        private String password = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class Gateway {
        private String mode = "mock";
        private String baseUrl = "http://localhost:8090";

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }
    }

    public static class Business {
        private String mode = "mock";
        private String baseUrl = "http://localhost:8081";

        public String getMode() {
            return mode;
        }

        public void setMode(String mode) {
            this.mode = mode;
        }

        public String getBaseUrl() {
            return baseUrl;
        }

        public void setBaseUrl(String baseUrl) {
            this.baseUrl = baseUrl;
        }
    }

    public static class Timeout {
        private Duration decompose = Duration.ofSeconds(30);
        private Duration daily = Duration.ofSeconds(15);
        private Duration idle = Duration.ofSeconds(5);
        private Duration tool = Duration.ofSeconds(3);

        public Duration getDecompose() {
            return decompose;
        }

        public void setDecompose(Duration decompose) {
            this.decompose = decompose;
        }

        public Duration getDaily() {
            return daily;
        }

        public void setDaily(Duration daily) {
            this.daily = daily;
        }

        public Duration getIdle() {
            return idle;
        }

        public void setIdle(Duration idle) {
            this.idle = idle;
        }

        public Duration getTool() {
            return tool;
        }

        public void setTool(Duration tool) {
            this.tool = tool;
        }
    }

    public static class Prompt {
        private String decomposeVersion = "decompose.system@v1";
        private String dailyVersion = "daily_report.system@v1";

        public String getDecomposeVersion() {
            return decomposeVersion;
        }

        public void setDecomposeVersion(String decomposeVersion) {
            this.decomposeVersion = decomposeVersion;
        }

        public String getDailyVersion() {
            return dailyVersion;
        }

        public void setDailyVersion(String dailyVersion) {
            this.dailyVersion = dailyVersion;
        }
    }
}
