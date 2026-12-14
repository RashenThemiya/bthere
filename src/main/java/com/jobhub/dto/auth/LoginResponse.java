package com.jobhub.dto.auth;

public record LoginResponse(
        String accessToken,
        String refreshToken,
        String tokenType,
        long expiresIn,
        CurrentUserResponse user
) {
    @Override public String toString() { return "LoginResponse[REDACTED]"; }
}
