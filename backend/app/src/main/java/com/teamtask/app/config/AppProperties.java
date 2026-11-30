package com.teamtask.app.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Arrays;
import java.util.List;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    private final Datasource datasource = new Datasource();
    private final Crypto crypto = new Crypto();
    private final Bootstrap bootstrap = new Bootstrap();
    private final Openapi openapi = new Openapi();
    private final Cors cors = new Cors();
    private final Snowflake snowflake = new Snowflake();

    public Datasource getDatasource() {
        return datasource;
    }

    public Crypto getCrypto() {
        return crypto;
    }

    public Bootstrap getBootstrap() {
        return bootstrap;
    }

    public Openapi getOpenapi() {
        return openapi;
    }

    public Cors getCors() {
        return cors;
    }

    public Snowflake getSnowflake() {
        return snowflake;
    }

    public static class Datasource {
        private final Pool migrator = new Pool();
        private final Pool app = new Pool();

        public Pool getMigrator() {
            return migrator;
        }

        public Pool getApp() {
            return app;
        }
    }

    public static class Pool {
        private String url;
        private String username;
        private String password;

        public String getUrl() {
            return url;
        }

        public void setUrl(String url) {
            this.url = url;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class Crypto {
        private String keyBase64 = "";
        private String keyPath = ".local/data-key.bin";
        private boolean generateIfMissing;

        public String getKeyBase64() {
            return keyBase64;
        }

        public void setKeyBase64(String keyBase64) {
            this.keyBase64 = keyBase64;
        }

        public String getKeyPath() {
            return keyPath;
        }

        public void setKeyPath(String keyPath) {
            this.keyPath = keyPath;
        }

        public boolean isGenerateIfMissing() {
            return generateIfMissing;
        }

        public void setGenerateIfMissing(boolean generateIfMissing) {
            this.generateIfMissing = generateIfMissing;
        }
    }

    public static class Bootstrap {
        private boolean enabled;
        private String tenantCode = "demo";
        private String tenantName = "演示租户";
        private String adminEmail = "admin@example.com";
        private String leaderEmail = "leader@example.com";
        private String employeeEmail = "employee@example.com";
        private String password = "";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getTenantCode() {
            return tenantCode;
        }

        public void setTenantCode(String tenantCode) {
            this.tenantCode = tenantCode;
        }

        public String getTenantName() {
            return tenantName;
        }

        public void setTenantName(String tenantName) {
            this.tenantName = tenantName;
        }

        public String getAdminEmail() {
            return adminEmail;
        }

        public void setAdminEmail(String adminEmail) {
            this.adminEmail = adminEmail;
        }

        public String getLeaderEmail() {
            return leaderEmail;
        }

        public void setLeaderEmail(String leaderEmail) {
            this.leaderEmail = leaderEmail;
        }

        public String getEmployeeEmail() {
            return employeeEmail;
        }

        public void setEmployeeEmail(String employeeEmail) {
            this.employeeEmail = employeeEmail;
        }

        public String getPassword() {
            return password;
        }

        public void setPassword(String password) {
            this.password = password;
        }
    }

    public static class Openapi {
        private boolean open;

        public boolean isPublic() {
            return open;
        }

        public void setPublic(boolean open) {
            this.open = open;
        }
    }

    public static class Cors {
        private String allowedOrigins = "http://localhost:5173";

        public String getAllowedOrigins() {
            return allowedOrigins;
        }

        public void setAllowedOrigins(String allowedOrigins) {
            this.allowedOrigins = allowedOrigins;
        }

        public List<String> origins() {
            return Arrays.stream(allowedOrigins.split(","))
                    .map(String::trim)
                    .filter(value -> !value.isEmpty())
                    .toList();
        }
    }

    public static class Snowflake {
        private long workerId = 1;

        public long getWorkerId() {
            return workerId;
        }

        public void setWorkerId(long workerId) {
            this.workerId = workerId;
        }
    }
}
