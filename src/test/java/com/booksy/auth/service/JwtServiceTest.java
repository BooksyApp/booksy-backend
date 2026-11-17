package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import javax.crypto.SecretKey;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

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

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("ISO: the token names its app next to the API audience; impersonation gets an owner's hub token")
    void tokenCarriesTheRolesApp() {
        org.assertj.core.api.Assertions.assertThat(jwt.parseToken(jwt.generateAccessToken("c@x.test", "CUSTOMER", 1L, null)).getAudience())
                .containsExactlyInAnyOrder("booksy-api", "web");
        // ImpersonationService.exchange mints the owner's token through this same call.
        org.assertj.core.api.Assertions.assertThat(jwt.parseToken(jwt.generateAccessToken("o@x.test", "BUSINESS_OWNER", 2L, 7L)).getAudience())
                .containsExactlyInAnyOrder("booksy-api", "hub");
        org.assertj.core.api.Assertions.assertThat(jwt.parseToken(jwt.generateAccessToken("s@x.test", "STAFF", 3L, 7L)).getAudience())
                .contains("hub");
        org.assertj.core.api.Assertions.assertThat(jwt.parseToken(jwt.generateAccessToken("a@x.test", "ADMIN", 4L, null)).getAudience())
                .containsExactlyInAnyOrder("booksy-api", "admin");
    }
}
