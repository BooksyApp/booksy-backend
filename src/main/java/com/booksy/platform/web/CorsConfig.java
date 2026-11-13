package com.booksy.platform.web;

import java.util.Arrays;
import java.util.List;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import org.springframework.web.filter.CorsFilter;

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
        // #106: only use allowedOriginPatterns for entries that actually contain a
        // wildcard. Plain origins go through the stricter exact-match setAllowedOrigins,
        // and a wildcard pattern combined with credentials is rejected outright — that
        // combination reflects Access-Control-Allow-Origin for any site.
        List<String> origins = split(allowedOrigins);
        List<String> exact = origins.stream().filter(o -> !o.contains("*")).toList();
        List<String> patterns = origins.stream().filter(o -> o.contains("*")).toList();
        if (allowCredentials && !patterns.isEmpty()) {
            throw new IllegalStateException("cors.allow-credentials=true is incompatible with "
                    + "wildcard origin patterns " + patterns + " — configure exact origins (#106)");
        }
        if (!exact.isEmpty()) {
            c.setAllowedOrigins(exact);
        }
        if (!patterns.isEmpty()) {
            c.setAllowedOriginPatterns(patterns);
        }
        c.setAllowedMethods(split(allowedMethods));
        c.setAllowedHeaders(split(allowedHeaders));
        c.setAllowCredentials(allowCredentials);
        c.setMaxAge(maxAge);
        // /ws/** is left to SockJS, which answers its own CORS from the same origin list
        // (WebSocketConfig). Handling it here as well stamped the response first without
        // Allow-Credentials, SockJS then stepped aside, and the browser refused /ws/info —
        // so a cross-origin manager app never got live calendar updates.
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource() {
            @Override
            public CorsConfiguration getCorsConfiguration(HttpServletRequest request) {
                String path = request.getRequestURI();
                if (path.equals("/ws") || path.startsWith("/ws/")) {
                    return null;
                }
                return super.getCorsConfiguration(request);
            }
        };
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
