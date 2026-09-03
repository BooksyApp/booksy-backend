package com.booksy.platform.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * The one SecurityFilterChain for the whole app. Merges auth-service's and
 * booking-service's configs — two chains in one application context would have meant
 * the first one matched swallowing every request, so they cannot simply coexist.
 *
 * Rules are the union of the two originals, ordered most-specific-first.
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final UrlBasedCorsConfigurationSource corsSource;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, UrlBasedCorsConfigurationSource corsSource) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.corsSource = corsSource;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)          // stateless JWT API, no browser sessions
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsSource))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Spring forwards here on any 4xx/5xx; authenticating it would mask a
                // public endpoint's real 400/409 behind an empty 403.
                .requestMatchers("/error").permitAll()
                .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                .requestMatchers("/ws/**").permitAll()

                // Unauthenticated auth flows.
                .requestMatchers(
                        "/api/auth/login",
                        "/api/auth/register/business",
                        "/api/auth/refresh",
                        "/api/auth/logout",
                        "/api/auth/validate"
                ).permitAll()

                // The customer app's booking creation. Reached at /api/public/bookings,
                // which the gateway used to rewrite to /api/bookings; BookingController now
                // answers on both. It stays authenticated (by the customer's own JWT),
                // exactly as booking-service required for POST /api/bookings. Must be
                // declared before the blanket /api/public/** rule below.
                .requestMatchers(HttpMethod.POST, "/api/public/bookings", "/api/bookings").authenticated()

                .requestMatchers("/api/public/**").permitAll()

                // Stripe payment webhook: called server-to-server by Stripe with no JWT.
                // Declared public in PublicRoutes.isPublic(); without a matching entry here
                // the request falls through to .anyRequest().authenticated() and Spring
                // Security 403s it before PaymentService.verifyWebhookEvent (which fails
                // closed on a missing/invalid signature) ever runs.
                // Declared public in PublicRoutes.java; must be mirrored here or Spring
                // Security 403s the request before signature verification ever runs
                // (PaymentService.verifyWebhookEvent, which fails closed).
                .requestMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll()

                // Customer endpoints authorize on the caller's own identity in the
                // controller; they still require a valid CUSTOMER JWT.
                .requestMatchers("/api/customer/**").authenticated()

                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
}
