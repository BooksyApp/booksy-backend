package com.booksy.platform.web;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

import java.util.Arrays;
import java.util.List;

/**
 * Replaces spring.cloud.gateway.globalcors. Origins, methods, headers, credentials and
 * max-age are carried over verbatim from the gateway config.
 *
 * Registered as an ordinary servlet filter at the very front of the chain rather than
 * inside the Spring Security chain, because the rate-limit and edge-auth filters run
 * before Spring Security and a rejected request must still carry CORS headers — otherwise
 * the browser reports an opaque CORS error instead of the real 401 or 429.
 */
@Configuration
public class CorsConfig {

    @Value("${cors.allowed-origins}")
    private String allowedOrigins;

    @Value("${cors.allowed-methods}")
    private String allowedMethods;

    @Value("${cors.allowed-headers}")
    private String allowedHeaders;

    @Value("${cors.allow-credentials:false}")
    private boolean allowCredentials;

    @Value("${cors.max-age:3600}")
    private long maxAge;

    private static List<String> split(String csv) {
        return Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }

    @Bean
    public UrlBasedCorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration c = new CorsConfiguration();
        // allowedOriginPatterns (not allowedOrigins) to match the gateway, which used
        // patterns so the ${VPS_IP} placeholder could expand.
        c.setAllowedOriginPatterns(split(allowedOrigins));
        c.setAllowedMethods(split(allowedMethods));
        c.setAllowedHeaders(split(allowedHeaders));
        c.setAllowCredentials(allowCredentials);
        c.setMaxAge(maxAge);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", c);
        return source;
    }

    @Bean
    public FilterRegistrationBean<CorsFilter> corsFilterRegistration(UrlBasedCorsConfigurationSource source) {
        FilterRegistrationBean<CorsFilter> reg = new FilterRegistrationBean<>(new CorsFilter(source));
        reg.setOrder(Ordered.HIGHEST_PRECEDENCE);   // before rate limiting (+10) and edge auth (+20)
        return reg;
    }
}
