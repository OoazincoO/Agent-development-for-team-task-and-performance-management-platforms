package com.teamtask.auth;

import com.teamtask.common.security.ActiveAccount;

public record IssuedSession(
        String accessToken,
        long expiresInSeconds,
        String refreshToken,
        String csrfToken,
        ActiveAccount account
) {

    public LoginResponse toResponse() {
        return new LoginResponse(accessToken, "Bearer", expiresInSeconds, MeResponse.from(account));
    }
}
