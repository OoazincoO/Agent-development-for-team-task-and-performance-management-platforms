package com.teamtask.auth;

import com.teamtask.common.error.ApiException;
import com.teamtask.common.error.ErrorCode;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;

@Component
public class AuthCookies {

    private final RefreshProperties properties;

    public AuthCookies(RefreshProperties properties) {
        this.properties = properties;
    }

    public void write(HttpServletResponse response, String refreshToken, String csrfToken) {
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie(refreshToken, properties.getTtl()).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, csrfCookie(csrfToken, properties.getTtl()).toString());
    }

    public void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, refreshCookie("", Duration.ZERO).toString());
        response.addHeader(HttpHeaders.SET_COOKIE, csrfCookie("", Duration.ZERO).toString());
    }

    public String readRefresh(HttpServletRequest request) {
        return read(request, properties.getCookieName());
    }

    public void verifyCsrf(HttpServletRequest request) {
        String header = request.getHeader("X-CSRF-Token");
        String cookie = read(request, properties.getCsrfCookieName());
        if (header == null || cookie == null || header.isBlank() || cookie.isBlank()
                || !MessageDigest.isEqual(header.getBytes(StandardCharsets.UTF_8), cookie.getBytes(StandardCharsets.UTF_8))) {
            throw ApiException.forbidden(ErrorCode.CSRF_REJECTED, "CSRF 令牌无效");
        }
    }

    private ResponseCookie refreshCookie(String value, Duration maxAge) {
        return base(properties.getCookieName(), value, maxAge).httpOnly(true).build();
    }

    private ResponseCookie csrfCookie(String value, Duration maxAge) {
        return base(properties.getCsrfCookieName(), value, maxAge).httpOnly(false).build();
    }

    private ResponseCookie.ResponseCookieBuilder base(String name, String value, Duration maxAge) {
        return ResponseCookie.from(name, value)
                .httpOnly(true)
                .secure(properties.isCookieSecure())
                .sameSite("Strict")
                .path(properties.getCookiePath())
                .maxAge(maxAge);
    }

    private static String read(HttpServletRequest request, String name) {
        Cookie[] cookies = request.getCookies();
        if (cookies == null) {
            return null;
        }
        for (Cookie cookie : cookies) {
            if (name.equals(cookie.getName())) {
                return cookie.getValue();
            }
        }
        return null;
    }
}
