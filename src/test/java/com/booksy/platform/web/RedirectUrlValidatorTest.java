package com.booksy.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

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

    @Test
    @DisplayName("hub fallback is the panel, a hub URL is kept, and withParam joins correctly")
    void hubFallbackAndParams() {
        RedirectUrlValidator r = new RedirectUrlValidator("https://getbooqi.tech",
                "https://getbooqi.tech/activity", "https://business.getbooqi.tech/");
        assertThat(r.sanitizeForHub("https://evil.example.com/")).isEqualTo("https://business.getbooqi.tech/");
        assertThat(r.sanitizeForHub(null)).isEqualTo("https://business.getbooqi.tech/");
        assertThat(r.sanitizeForHub("https://business.getbooqi.tech/42_abc/promotion?paid=1"))
                .isEqualTo("https://business.getbooqi.tech/42_abc/promotion?paid=1");
        assertThat(r.sanitize(null)).isEqualTo("https://getbooqi.tech/activity");
        assertThat(RedirectUrlValidator.withParam("https://x/y?paid=1", "session_id=1")).isEqualTo("https://x/y?paid=1&session_id=1");
        assertThat(RedirectUrlValidator.withParam("https://x/y", "session_id=1")).isEqualTo("https://x/y?session_id=1");
    }
}
