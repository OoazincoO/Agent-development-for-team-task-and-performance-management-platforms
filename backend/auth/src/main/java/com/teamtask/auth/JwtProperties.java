package com.teamtask.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.jwt")
public class JwtProperties {

    private String issuer = "teamtask";
    private Duration accessTokenTtl = Duration.ofMinutes(15);
    private String privateKeyPath = ".local/jwt-private.pem";
    private String publicKeyPath = ".local/jwt-public.pem";
    private boolean generateIfMissing = false;
    private boolean inMemory = false;
    private String delegationPrivateKeyPath = ".local/jwt-obo-private.pem";
    private String delegationPublicKeyPath = ".local/jwt-obo-public.pem";

    public String getIssuer() {
        return issuer;
    }

    public void setIssuer(String issuer) {
        this.issuer = issuer;
    }

    public Duration getAccessTokenTtl() {
        return accessTokenTtl;
    }

    public void setAccessTokenTtl(Duration accessTokenTtl) {
        this.accessTokenTtl = accessTokenTtl;
    }

    public String getPrivateKeyPath() {
        return privateKeyPath;
    }

    public void setPrivateKeyPath(String privateKeyPath) {
        this.privateKeyPath = privateKeyPath;
    }

    public String getPublicKeyPath() {
        return publicKeyPath;
    }

    public void setPublicKeyPath(String publicKeyPath) {
        this.publicKeyPath = publicKeyPath;
    }

    public boolean isGenerateIfMissing() {
        return generateIfMissing;
    }

    public void setGenerateIfMissing(boolean generateIfMissing) {
        this.generateIfMissing = generateIfMissing;
    }

    public boolean isInMemory() {
        return inMemory;
    }

    public void setInMemory(boolean inMemory) {
        this.inMemory = inMemory;
    }

    public String getDelegationPrivateKeyPath() {
        return delegationPrivateKeyPath;
    }

    public void setDelegationPrivateKeyPath(String delegationPrivateKeyPath) {
        this.delegationPrivateKeyPath = delegationPrivateKeyPath;
    }

    public String getDelegationPublicKeyPath() {
        return delegationPublicKeyPath;
    }

    public void setDelegationPublicKeyPath(String delegationPublicKeyPath) {
        this.delegationPublicKeyPath = delegationPublicKeyPath;
    }
}
