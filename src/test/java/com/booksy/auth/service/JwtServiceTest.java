package com.booksy.auth.service;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #24: issued access tokens carry iss/aud/jti and parseToken validates them. */
class JwtServiceTest {

    private static final String SECRET = "unit-test-secret-that-is-definitely-long-enough-32+";
    private JwtService jwt;

    @BeforeEach
    void setUp() {
        jwt = new JwtService();
        ReflectionTestUtils.setField(jwt, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(jwt, "jwtExpirationMs", 60_000L);
        ReflectionTestUtils.setField(jwt, "refreshExpirationMs", 120_000L);
        ReflectionTestUtils.setField(jwt, "issuer", "booksy");
        ReflectionTestUtils.setField(jwt, "audience", "booksy-api");
    }

    @Test
    @DisplayName("a generated token carries issuer, audience and a unique jti")
    void generatedTokenHasStandardClaims() {
        Claims a = jwt.parseToken(jwt.generateAccessToken("o@x.test", "OWNER", 1L, 2L));
        Claims b = jwt.parseToken(jwt.generateAccessToken("o@x.test", "OWNER", 1L, 2L));

        assertThat(a.getIssuer()).isEqualTo("booksy");
        assertThat(a.getAudience()).contains("booksy-api");
        assertThat(a.getId()).isNotBlank();
        assertThat(a.getId()).isNotEqualTo(b.getId());
    }

    @Test
    @DisplayName("a token from another issuer is rejected")
    void wrongIssuerRejected() {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String foreign = Jwts.builder()
                .issuer("evil").audience().add("booksy-api").and()
                .subject("o@x.test").expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key).compact();

        assertThatThrownBy(() -> jwt.parseToken(foreign)).isInstanceOf(JwtException.class);
    }

    @Test
    @DisplayName("a token for another audience is rejected")
    void wrongAudienceRejected() {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String foreign = Jwts.builder()
                .issuer("booksy").audience().add("some-other-api").and()
                .subject("o@x.test").expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key).compact();

        assertThatThrownBy(() -> jwt.parseToken(foreign)).isInstanceOf(JwtException.class);
    }
}
