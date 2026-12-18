package com.teamtask.auth;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "app.security")
public class LoginSecurityProperties {

    private int maxFailures = 5;
    private Duration lockDuration = Duration.ofMinutes(15);
    private int captchaAfterFailures = 2;
    private int ipMaxAttempts = 60;
    private Duration ipWindow = Duration.ofMinutes(15);
    private int captchaIpMaxPerMinute = 30;

    public int getMaxFailures() {
        return maxFailures;
    }

    public void setMaxFailures(int maxFailures) {
        this.maxFailures = maxFailures;
    }

    public Duration getLockDuration() {
        return lockDuration;
    }

    public void setLockDuration(Duration lockDuration) {
        this.lockDuration = lockDuration;
    }

    public int getCaptchaAfterFailures() {
        return captchaAfterFailures;
    }

    public void setCaptchaAfterFailures(int captchaAfterFailures) {
        this.captchaAfterFailures = captchaAfterFailures;
    }

    public int getIpMaxAttempts() {
        return ipMaxAttempts;
    }

    public void setIpMaxAttempts(int ipMaxAttempts) {
        this.ipMaxAttempts = ipMaxAttempts;
    }

    public Duration getIpWindow() {
        return ipWindow;
    }

    public void setIpWindow(Duration ipWindow) {
        this.ipWindow = ipWindow;
    }

    public int getCaptchaIpMaxPerMinute() {
        return captchaIpMaxPerMinute;
    }

    public void setCaptchaIpMaxPerMinute(int captchaIpMaxPerMinute) {
        this.captchaIpMaxPerMinute = captchaIpMaxPerMinute;
    }
}
