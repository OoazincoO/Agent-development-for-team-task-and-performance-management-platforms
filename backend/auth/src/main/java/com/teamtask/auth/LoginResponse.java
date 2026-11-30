package com.teamtask.auth;

public record LoginResponse(String accessToken, String tokenType, long expiresIn, MeResponse user) {
}
