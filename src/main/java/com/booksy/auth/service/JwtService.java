package com.booksy.auth.service;

import java.nio.charset.StandardCharsets;
import java.util.Date;
import java.util.UUID;

import javax.crypto.SecretKey;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
public class JwtService {

    @Value("${jwt.secret:local-dev-only-secret-change-in-prod!!}")
    private String jwtSecret;

    @Value("${jwt.expiration:86400000}")
    private long jwtExpirationMs;

    @Value("${jwt.refresh-expiration:2592000000}")
    private long refreshExpirationMs;

    @Value("${jwt.issuer:booksy}")
    private String issuer;

    @Value("${jwt.audience:booksy-api}")
    private String audience;

    private SecretKey getSigningKey() {
        return Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Generates a signed JWT access token.
     * Subject is the user's email (matching booking-service's claims.getSubject() usage).
     * Claims include "role", "userId", and "businessId" as expected by all downstream services.
     */
    public String generateAccessToken(String email, String role, Long userId, Long businessId) {
        return generateAccessToken(email, com.booksy.platform.security.AppAudience.forRole(role), role, userId, businessId);
    }

    /**
     * MULTI-ROLE: the app (web | hub | admin) is chosen by the caller (the context being signed in to), and
     * {@code role} is the legacy role claim for that context, kept so installed apps read the same shape.
     */
    public String generateAccessToken(String email, String app, String role, Long userId, Long businessId) {
        Date now = new Date();
        Date expiry = new Date(now.getTime() + jwtExpirationMs);

        // ISO: the app this token is for (web | hub | admin) sits next to the API audience.
        var aud = Jwts.builder().issuer(issuer).audience().add(audience);
        if (app != null) aud.add(app);
        String token = aud.and()
                .id(UUID.randomUUID().toString())          // jti — enables per-token tracking/revocation
                .subject(email)
                .claim("role", role)
                // UUID phase 2: public ids only — the internal number never reaches the client.
                .claim("userId", publicOf(com.booksy.platform.ids.api.PublicIdKind.USER, userId))
                .claim("businessId", businessId == null || businessId == 0
                        ? null : publicOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS, businessId))
                .issuedAt(now)
                .expiration(expiry)
                .signWith(getSigningKey())
                .compact();

        log.info("Generated access token for user [{}] with role [{}], expires at [{}]", com.booksy.platform.LogMask.email(email), role, expiry);
        return token;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.ids.api.PublicIds publicIds;

    /** The row's public UUID as a string; unit tests without a PublicIds bean keep the number. */
    private Object publicOf(com.booksy.platform.ids.api.PublicIdKind kind, Long id) {
        if (id == null) return null;
        if (publicIds == null) return id;
        return publicIds.toPublic(kind, id).toString();
    }

    /**
     * Generates a random UUID to be stored as a refresh token in the DB.
     */
    public String generateRefreshTokenValue() {
        return UUID.randomUUID().toString();
    }

    /**
     * Returns how many milliseconds a refresh token is valid.
     */
    public long getRefreshExpirationMs() {
        return refreshExpirationMs;
    }

    /**
     * Parses and validates a JWT. Returns the Claims payload.
     * Throws JwtException (or subclass) if invalid or expired.
     */
    public Claims parseToken(String token) {
        Claims claims = Jwts.parser()
                .verifyWith(getSigningKey())   // HMAC key -> only HS* algorithms are accepted
                .requireIssuer(issuer)
                .build()
                .parseSignedClaims(token)
                .getPayload();
        if (claims.getAudience() == null || !claims.getAudience().contains(audience)) {
            throw new JwtException("JWT audience does not contain the expected value [" + audience + "]");
        }
        return claims;
    }

    /**
     * Returns true if the token can be parsed and is not expired.
     */
    public boolean isTokenValid(String token) {
        try {
            parseToken(token);
            return true;
        } catch (JwtException | IllegalArgumentException e) {
            log.debug("JWT validation failed: {}", e.getMessage());  // #100: debug, not warn (log-flood)
            return false;
        }
    }

    /**
     * Strips "Bearer " prefix if present and returns the raw token string.
     */
    public String extractRawToken(String bearerToken) {
        if (bearerToken != null && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return bearerToken;
    }
}
