package com.booksy.platform.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** #39: caller-supplied Stripe redirect URLs must be clamped to trusted origins. */
class RedirectUrlValidatorTest {

    private final RedirectUrlValidator v = new RedirectUrlValidator(
            "http://localhost:5173,https://salon-hub-omega.vercel.app,http://187.124.190.92",
            "http://localhost:5173/calendar");

    @Test
    @DisplayName("a URL on a trusted origin (any path) is kept")
    void trustedKept() {
        assertThat(v.sanitize("http://localhost:5173/calendar?x=1")).isEqualTo("http://localhost:5173/calendar?x=1");
        assertThat(v.sanitize("https://salon-hub-omega.vercel.app/booking/42/paid"))
                .isEqualTo("https://salon-hub-omega.vercel.app/booking/42/paid");
    }

    @Test
    @DisplayName("an untrusted host falls back to the default")
    void untrustedRejected() {
        assertThat(v.sanitize("https://evil.example.com/phish")).isEqualTo("http://localhost:5173/calendar");
        assertThat(v.sanitize("https://salon-hub-omega.vercel.app.evil.com/")).isEqualTo("http://localhost:5173/calendar");
    }

    @Test
    @DisplayName("scheme downgrade to a trusted host is still rejected (origin includes scheme)")
    void schemeMismatchRejected() {
        assertThat(v.sanitize("https://187.124.190.92/")).isEqualTo("http://localhost:5173/calendar"); // allow-list has http, not https
    }

    @Test
    @DisplayName("null / blank / garbage → default")
    void junkToDefault() {
        assertThat(v.sanitize(null)).isEqualTo("http://localhost:5173/calendar");
        assertThat(v.sanitize("   ")).isEqualTo("http://localhost:5173/calendar");
        assertThat(v.sanitize("javascript:alert(1)")).isEqualTo("http://localhost:5173/calendar");
        assertThat(v.sanitize("not a url")).isEqualTo("http://localhost:5173/calendar");
    }

    @Test
    @DisplayName("an explicit trusted fallback is honoured over the default")
    void explicitFallback() {
        assertThat(v.sanitize("https://evil.com", "http://localhost:5173/home"))
                .isEqualTo("http://localhost:5173/home");
    }
}
