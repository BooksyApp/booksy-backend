package com.booksy.platform.security;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;

class JwtAuthFilterTest {

    private static final String SECRET = "test-secret-that-is-long-enough-for-hmac-sha256!!";

    private JwtAuthFilter filter;

    @BeforeEach
    void setUp() {
        filter = new JwtAuthFilter(org.mockito.Mockito.mock(com.booksy.platform.security.AccessTokenDenylist.class));
        ReflectionTestUtils.setField(filter, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(filter, "jwtIssuer", "booksy");
        // ensure no leftover security context
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("signingKey() caches the derived SecretKey instance")
    void signingKeyIsCached() {
        SecretKey first = (SecretKey) ReflectionTestUtils.invokeMethod(filter, "signingKey");
        SecretKey second = (SecretKey) ReflectionTestUtils.invokeMethod(filter, "signingKey");

        assertThat(first).isNotNull();
        assertThat(second).isNotNull();
        assertThat(first).isSameAs(second);
    }

    @Test
    @DisplayName("valid token authenticates and populates SecurityContext")
    void validTokenAuthenticates() throws Exception {
        // build a token signed with the same secret
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String token = Jwts.builder()
                .issuer("booksy")
                .subject("owner@salon.test")
                .claim("role", "OWNER")
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key)
                .compact();

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + token);

        MockHttpServletResponse resp = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();

        filter.doFilter(req, resp, chain);

        var auth = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        assertThat(auth).isNotNull();
        assertThat(auth.getName()).isEqualTo("owner@salon.test");
    }
}
