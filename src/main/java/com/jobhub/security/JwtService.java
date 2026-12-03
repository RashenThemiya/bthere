package com.jobhub.security;

import com.jobhub.entity.auth.User;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;

@Service
public class JwtService {

    private final SecretKey key;
    private final long accessTokenSeconds;

    public JwtService(
            @Value("${app.security.jwt.secret}") String secret,
            @Value("${app.security.jwt.access-token-seconds}") long accessTokenSeconds
    ) {
        if (!StringUtils.hasText(secret) || secret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("JWT_SECRET must contain at least 32 characters");
        }
        if (accessTokenSeconds <= 0) {
            throw new IllegalStateException("JWT access-token lifetime must be positive");
        }

        this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
        this.accessTokenSeconds = accessTokenSeconds;
    }

    public String createAccessToken(User user, List<String> roles) {
        return createAccessToken(user, roles, null);
    }

    /**
     * {@code sessionId} is written as the {@code sid} claim. The auth filter rejects the token as soon as that
     * session is revoked, so signing a device out takes effect immediately instead of at token expiry.
     */
    public String createAccessToken(User user, List<String> roles, Long sessionId) {
        Instant issuedAt = Instant.now();

        var builder = Jwts.builder()
                .subject(user.getUserId().toString())
                .claim("username", user.getUsername())
                .claim("roles", roles);
        if (sessionId != null) builder.claim("sid", sessionId);
        return builder
                .issuedAt(Date.from(issuedAt))
                .expiration(Date.from(issuedAt.plusSeconds(accessTokenSeconds)))
                .signWith(key)
                .compact();
    }

    public Long extractUserId(String token) {
        return Long.valueOf(claims(token).getSubject());
    }

    /** The {@code sid} claim, or null for a token without one. */
    public Long extractSessionId(String token) {
        Object sid = claims(token).get("sid");
        return sid == null ? null : Long.valueOf(sid.toString());
    }

    /** Expiry of a valid token; used to close long-lived WebSocket connections when their token runs out. */
    public Instant extractExpiry(String token) {
        return claims(token).getExpiration().toInstant();
    }

    private Claims claims(String token) {
        return Jwts.parser()
                .verifyWith(key)
                .build()
                .parseSignedClaims(token)
                .getPayload();
    }

    public long getAccessTokenSeconds() {
        return accessTokenSeconds;
    }
}
