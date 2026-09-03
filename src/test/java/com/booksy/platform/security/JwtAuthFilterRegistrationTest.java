package com.booksy.platform.security;

import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * #90: JwtAuthFilter must run only via the Security chain, never as an
 * auto-registered servlet-container filter.
 */
class JwtAuthFilterRegistrationTest {

    @Test
    void containerRegistrationIsDisabled() {
        SecurityConfig config = new SecurityConfig(mock(JwtAuthFilter.class),
                mock(org.springframework.web.cors.UrlBasedCorsConfigurationSource.class));

        FilterRegistrationBean<JwtAuthFilter> reg =
                config.jwtAuthFilterRegistration(mock(JwtAuthFilter.class));

        assertThat(reg.isEnabled()).isFalse();
    }
}
