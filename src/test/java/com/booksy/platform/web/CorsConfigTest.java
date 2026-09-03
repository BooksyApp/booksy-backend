package com.booksy.platform.web;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #106: wildcard-capable origin patterns must not silently combine with credentials,
 * and plain origins must go through exact-match {@code setAllowedOrigins}.
 */
class CorsConfigTest {

    private CorsConfig config(String origins, boolean credentials) {
        CorsConfig c = new CorsConfig();
        ReflectionTestUtils.setField(c, "allowedOrigins", origins);
        ReflectionTestUtils.setField(c, "allowedMethods", "GET,POST");
        ReflectionTestUtils.setField(c, "allowedHeaders", "Content-Type,Authorization");
        ReflectionTestUtils.setField(c, "allowCredentials", credentials);
        ReflectionTestUtils.setField(c, "maxAge", 3600L);
        return c;
    }

    private CorsConfiguration built(CorsConfig c) {
        UrlBasedCorsConfigurationSource src =
                (UrlBasedCorsConfigurationSource) c.corsConfigurationSource();
        return src.getCorsConfigurations().get("/**");
    }

    @Test
    void plainOriginsUseExactMatchNotPatterns() {
        CorsConfiguration cc = built(config("https://app.booksy.com,https://admin.booksy.com", false));

        assertThat(cc.getAllowedOrigins()).containsExactly("https://app.booksy.com", "https://admin.booksy.com");
        assertThat(cc.getAllowedOriginPatterns()).isNull();
    }

    @Test
    void wildcardEntryStaysInPatternsList() {
        CorsConfiguration cc = built(config("https://app.booksy.com,https://*.preview.booksy.com", false));

        assertThat(cc.getAllowedOrigins()).containsExactly("https://app.booksy.com");
        assertThat(cc.getAllowedOriginPatterns()).containsExactly("https://*.preview.booksy.com");
    }

    @Test
    void wildcardPatternWithCredentialsIsRejected() {
        assertThatThrownBy(() -> built(config("https://*.booksy.com", true)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("allow-credentials");
    }
}
