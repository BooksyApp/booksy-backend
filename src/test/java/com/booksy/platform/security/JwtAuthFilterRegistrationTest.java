package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

/**
 * #90: JwtAuthFilter must run only via the Security chain, never as an
 * auto-registered servlet-container filter.
 */
class JwtAuthFilterRegistrationTest {

    @Test
    void containerRegistrationIsDisabled() {
        SecurityConfig config = new SecurityConfig(mock(JwtAuthFilter.class), mock(ApiKeyAuthFilter.class),
                mock(org.springframework.web.cors.UrlBasedCorsConfigurationSource.class));

        FilterRegistrationBean<JwtAuthFilter> reg =
                config.jwtAuthFilterRegistration(mock(JwtAuthFilter.class));

        assertThat(reg.isEnabled()).isFalse();
    }

    @Test
    void apiKeyFilterContainerRegistrationIsDisabled() {
        SecurityConfig config = new SecurityConfig(mock(JwtAuthFilter.class), mock(ApiKeyAuthFilter.class),
                mock(org.springframework.web.cors.UrlBasedCorsConfigurationSource.class));

        assertThat(config.apiKeyAuthFilterRegistration(mock(ApiKeyAuthFilter.class)).isEnabled()).isFalse();
    }
}
