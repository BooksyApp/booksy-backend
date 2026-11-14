package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Date;
import java.util.Optional;

import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

class OAuthTokenVerifierTest {

    private static KeyPair good;
    private static KeyPair other;

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        good = g.generateKeyPair();
        other = g.generateKeyPair();
    }

    private final OAuthTokenVerifier verifier = new OAuthTokenVerifier(
            (url, kid) -> "k1".equals(kid) ? Optional.of(good.getPublic()) : Optional.empty(),
            "g-client, g-client-2", "a-client");

    private String token(KeyPair signer, String iss, String aud, long expiresInMs, Object emailVerified, String email) {
        var b = Jwts.builder().header().keyId("k1").and()
                .issuer(iss).audience().add(aud).and().subject("sub-1")
                .expiration(new Date(System.currentTimeMillis() + expiresInMs))
                .claim("email", email);
        if (emailVerified != null) b.claim("email_verified", emailVerified);
        return b.signWith(signer.getPrivate(), Jwts.SIG.RS256).compact();
    }

    private String google(KeyPair k, String iss, String aud, long exp, Object ev) {
        return token(k, iss, aud, exp, ev, "Jane@Example.com");
    }

    @Test
    void acceptsValidGoogleToken() {
        OAuthIdentity id = verifier.verify("google", google(good, "https://accounts.google.com", "g-client-2", 60_000, true));
        assertThat(id.email()).isEqualTo("jane@example.com");
        assertThat(id.provider()).isEqualTo("google");
        assertThat(verifier.verify("google", google(good, "accounts.google.com", "g-client", 60_000, "true")).subject())
                .isEqualTo("sub-1");
    }

    @Test
    void acceptsValidAppleTokenWithoutEmailVerifiedClaim() {
        OAuthIdentity id = verifier.verify("apple",
                token(good, "https://appleid.apple.com", "a-client", 60_000, null, "x@privaterelay.appleid.com"));
        assertThat(id.email()).isEqualTo("x@privaterelay.appleid.com");
    }

    @Test
    void rejectsWrongAudience() {
        assertRejected(google(good, "https://accounts.google.com", "someone-else", 60_000, true));
    }

    @Test
    void rejectsWrongIssuer() {
        assertRejected(google(good, "https://evil.example.com", "g-client", 60_000, true));
        assertThatThrownBy(() -> verifier.verify("apple", google(good, "https://accounts.google.com", "a-client", 60_000, true)))
                .isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void rejectsExpired() {
        assertRejected(google(good, "https://accounts.google.com", "g-client", -3_600_000, true));
    }

    @Test
    void rejectsBadSignatureAndUnsigned() {
        assertRejected(google(other, "https://accounts.google.com", "g-client", 60_000, true));
        String unsigned = Jwts.builder().header().keyId("k1").and().issuer("https://accounts.google.com")
                .audience().add("g-client").and().claim("email", "a@b.c").claim("email_verified", true).compact();
        assertRejected(unsigned);
    }

    @Test
    void rejectsUnverifiedGoogleEmail() {
        assertRejected(google(good, "https://accounts.google.com", "g-client", 60_000, false));
    }

    @Test
    void unconfiguredProviderIs404() {
        OAuthTokenVerifier off = new OAuthTokenVerifier((u, k) -> Optional.empty(), "", "");
        assertThat(off.isConfigured("google")).isFalse();
        assertThat(off.primaryClientId("apple")).isNull();
        assertThatThrownBy(() -> off.verify("google", "x"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }

    private void assertRejected(String t) {
        assertThatThrownBy(() -> verifier.verify("google", t))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(401));
    }
}
