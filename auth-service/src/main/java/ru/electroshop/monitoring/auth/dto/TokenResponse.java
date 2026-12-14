package ru.electroshop.monitoring.auth.dto;

import java.time.Instant;

/** Answer of login and refresh. */
public record TokenResponse(String token, String tokenType, Instant expiresAt, UserDto user) {
    public static TokenResponse bearer(String token, Instant expiresAt, UserDto user) {
        return new TokenResponse(token, "Bearer", expiresAt, user);
    }
}
