package ru.electroshop.monitoring.common.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;

/**
 * HS256 JWT: claims sub (login), role (role code), uid (app_user.id). Lifetime 8 h by default.
 * The same key (env JWT_SECRET, at least 32 bytes) is shared by auth-service, api-gateway and all services.
 */
public class JwtService {
    private final SecretKey key;
    private final Duration ttl;

    public JwtService(String signingKey, Duration ttl) {
        byte[] bytes = signingKey.getBytes(StandardCharsets.UTF_8);
        if (bytes.length < 32) {
            throw new IllegalArgumentException("JWT signing key must be at least 32 bytes (env JWT_SECRET)");
        }
        this.key = Keys.hmacShaKeyFor(bytes);
        this.ttl = ttl;
    }

    public String issue(String login, String role, Integer userId) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(login)
                .claim("role", role)
                .claim("uid", userId)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key, Jwts.SIG.HS256)
                .compact();
    }

    /** @throws io.jsonwebtoken.JwtException if the token is invalid or expired */
    public MonitoringPrincipal parse(String token) {
        Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
        Number uid = c.get("uid", Number.class);
        return new MonitoringPrincipal(c.getSubject(), c.get("role", String.class),
                uid == null ? null : uid.intValue());
    }

    public Duration ttl() {
        return ttl;
    }
}
