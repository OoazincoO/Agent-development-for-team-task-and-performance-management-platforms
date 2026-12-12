package com.teamtask.llmgw.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.List;

@ConfigurationProperties(prefix = "llmgw")
public class GatewayProperties {

    private String upstream = "mock";
    private String callMode = "LIVE";
    private String authMode = "dev";
    private String masterKey = "";
    private String masterKeyId = "local";
    private String routingLocation = "classpath:config/model-routing.yaml";
    private long retryBackoffMillis = 500;
    private long upstreamTimeoutMs = 30_000;
    private String defaultBaseUrl = "https://api.deepseek.com";
    private List<String> baseUrlAllowlist = new ArrayList<>(List.of("https://api.deepseek.com"));

    public String getUpstream() {
        return upstream;
    }

    public void setUpstream(String upstream) {
        this.upstream = upstream;
    }

    public String getCallMode() {
        return callMode;
    }

    public void setCallMode(String callMode) {
        this.callMode = callMode;
    }

    public String getAuthMode() {
        return authMode;
    }

    public void setAuthMode(String authMode) {
        this.authMode = authMode;
    }

    public String getMasterKey() {
        return masterKey;
    }

    public void setMasterKey(String masterKey) {
        this.masterKey = masterKey;
    }

    public String getMasterKeyId() {
        return masterKeyId;
    }

    public void setMasterKeyId(String masterKeyId) {
        this.masterKeyId = masterKeyId;
    }

    public String getRoutingLocation() {
        return routingLocation;
    }

    public void setRoutingLocation(String routingLocation) {
        this.routingLocation = routingLocation;
    }

    public long getRetryBackoffMillis() {
        return retryBackoffMillis;
    }

    public void setRetryBackoffMillis(long retryBackoffMillis) {
        this.retryBackoffMillis = retryBackoffMillis;
    }

    public long getUpstreamTimeoutMs() {
        return upstreamTimeoutMs;
    }

    public void setUpstreamTimeoutMs(long upstreamTimeoutMs) {
        this.upstreamTimeoutMs = upstreamTimeoutMs;
    }

    public String getDefaultBaseUrl() {
        return defaultBaseUrl;
    }

    public void setDefaultBaseUrl(String defaultBaseUrl) {
        this.defaultBaseUrl = defaultBaseUrl;
    }

    public List<String> getBaseUrlAllowlist() {
        return baseUrlAllowlist;
    }

    public void setBaseUrlAllowlist(List<String> baseUrlAllowlist) {
        this.baseUrlAllowlist = baseUrlAllowlist;
    }

    public boolean liveUpstream() {
        return "deepseek".equalsIgnoreCase(upstream);
    }
}
