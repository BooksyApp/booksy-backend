package com.booksy.platform.security;

import org.springframework.boot.web.servlet.FilterRegistrationBean;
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
// @PreAuthorize on PlatformAdminController is the second lock on /api/admin/**; without
// this it is an annotation Spring ignores, which is worse than not having it.
@org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity
public class SecurityConfig {

    private final JwtAuthFilter jwtAuthFilter;
    private final ApiKeyAuthFilter apiKeyAuthFilter;
    private final UrlBasedCorsConfigurationSource corsSource;

    public SecurityConfig(JwtAuthFilter jwtAuthFilter, ApiKeyAuthFilter apiKeyAuthFilter,
                          UrlBasedCorsConfigurationSource corsSource) {
        this.jwtAuthFilter = jwtAuthFilter;
        this.apiKeyAuthFilter = apiKeyAuthFilter;
        this.corsSource = corsSource;
    }

    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http) throws Exception {
        http
            .csrf(AbstractHttpConfigurer::disable)          // stateless JWT API, no browser sessions
            .httpBasic(AbstractHttpConfigurer::disable)
            .formLogin(AbstractHttpConfigurer::disable)
            .cors(cors -> cors.configurationSource(corsSource))
            // #107: response security headers. HSTS (1y, subdomains), deny framing,
            // nosniff, a locked-down CSP (this is a JSON API — it serves no HTML/JS),
            // and a strict referrer policy.
            .headers(h -> h
                .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000))
                .frameOptions(fo -> fo.deny())
                .contentTypeOptions(org.springframework.security.config.Customizer.withDefaults())
                .contentSecurityPolicy(csp -> csp.policyDirectives(
                        "default-src 'none'; frame-ancestors 'none'; base-uri 'none'"))
                .referrerPolicy(rp -> rp.policy(
                        org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                // Spring forwards here on any 4xx/5xx; authenticating it would mask a
                // public endpoint's real 400/409 behind an empty 403.
                // The platform back office. Gated here as well as by @PreAuthorize on the
                // controller: this is the only surface allowed to read across tenants, and
                // a routing mistake in one file should not be enough to open it.
                .requestMatchers("/api/admin/**").hasRole("ADMIN")
                // FG-W5-11: the open API. Only ApiKeyAuthFilter can grant ROLE_API_KEY (a valid key,
                // never a JWT), and nothing else is reachable with it (see AppAudience / PublicRoutes).
                .requestMatchers("/api/v1/ext/**").hasRole("API_KEY")
                .requestMatchers("/error").permitAll()
                .requestMatchers("/actuator/health", "/actuator/info").permitAll()
                // SEC-2026-11-15-05: metrics/prometheus list every route, its traffic and
                // error rates, JVM and pool internals. Any signed-in customer could read them.
                .requestMatchers("/actuator/**").hasRole("ADMIN")
                // SEC-22: sends a booqi-branded booking email to any address with any text.
                // Nothing in the apps calls it (the backend notifies in-process); only ops may.
                .requestMatchers("/api/notifications/booking-event").hasRole("ADMIN")
                .requestMatchers("/swagger-ui/**", "/swagger-ui.html", "/v3/api-docs/**").permitAll()  // #154
                .requestMatchers("/ws/**").permitAll()

                // Unauthenticated auth flows.
                .requestMatchers(
                        "/api/auth/login",
                        "/api/auth/register/business",
                        "/api/auth/refresh",
                        "/api/auth/logout",
                        "/api/auth/validate"
                ).permitAll()

                // The admin BookingController. Its gateway-era /api/public/bookings alias
                // was removed (#36); belt-and-braces, nothing under that path is public.
                .requestMatchers("/api/public/bookings", "/api/public/bookings/**").authenticated()
                .requestMatchers(HttpMethod.POST, "/api/bookings").authenticated()

                // #111: the routes under /api/public/** are enumerated, not blanket-permitted,
                // so a controller newly mapped there is authenticated by default. Mirrors
                // PublicRoutes.isPublic().
                .requestMatchers(HttpMethod.POST,
                        "/api/public/auth/register",
                        "/api/public/auth/register/customer",
                        "/api/public/auth/login",
                        "/api/public/auth/oauth/*",
                        // A customer who cannot sign in is the only one who needs these,
                        // so they cannot sit behind a token.
                        "/api/public/auth/password/forgot",
                        "/api/public/auth/password/reset",
                        "/api/public/auth/password/reset-code",
                        // Email OTP: the account cannot sign in until it has entered the code.
                        "/api/public/auth/email/verify",
                        "/api/public/auth/email/resend",
                        // #143: a promoted salon was opened. Browsing is anonymous, so a
                        // click rate counting only signed-in taps would understate what the
                        // salon paid for. Kept in lock-step with PublicRoutes.
                        "/api/public/promotions/*/click",
                        // ADS-01: viewable impressions and signed clicks reported by the web.
                        "/api/public/promotions/events",
                        // One-click unsubscribe from an emailed, HMAC-signed link.
                        "/api/public/unsubscribe",
                        // SMS provider callback (STOP replies); the shared secret header is the credential.
                        "/api/public/sms/inbound",
                        // A-01: one-time impersonation code -> owner session (the code is the credential).
                        "/api/public/impersonation/exchange",
                        "/api/public/staff-invites/*/accept").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/public/staff-invites/*").permitAll()
                // Assisted onboarding: the set-password page asks whose salon the emailed link is for (the token is the credential).
                .requestMatchers(HttpMethod.GET, "/api/public/auth/assisted-claim/*").permitAll()
                // The share link https://getbooqi.tech/r/<code> asks whether a code is real.
                .requestMatchers(HttpMethod.GET, "/api/public/referral/*").permitAll()
                // Short link on a flyer / QR code (302 to a path on the site; kept in lock-step with PublicRoutes).
                .requestMatchers(HttpMethod.GET, "/api/public/go/*").permitAll()
                // FG-B-07: the tracked link in a campaign message; the signed token is the credential.
                .requestMatchers(HttpMethod.GET, "/api/public/campaign-click/*").permitAll()
                // Support without an account: open a ticket, or read/reply by the signed email link.
                .requestMatchers(HttpMethod.POST, "/api/public/salon-interest").permitAll()
                // Salon acquisition funnel: anonymous app/landing steps (whitelisted, capped, no PII).
                .requestMatchers(HttpMethod.POST, "/api/public/funnel/events").permitAll()
                // Android closed test: anonymous tester request (always 204, per-IP cap).
                .requestMatchers(HttpMethod.POST, "/api/public/android-tester").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/support/tickets",
                        "/api/public/support/tickets/*/replies").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/public/support/tickets/*").permitAll()
                // UX-2: slot holds before sign-in. Kept in lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.POST, "/api/public/studios/*/holds").permitAll()
                .requestMatchers(HttpMethod.DELETE, "/api/public/studios/*/holds/*").permitAll()
                // FG-W3-01: hold every segment of a package while the customer checks out.
                .requestMatchers(HttpMethod.POST, "/api/public/studios/*/packages/*/holds").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/studios/*/basket/slots").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/studios/*/basket/slots/range").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/studios/*/basket/holds").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/public/studios/**", "/api/public/salons/**").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/public/uploads/*").permitAll()
                // Looks feed and the stories rail: approved content only. Lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/looks", "/api/public/looks/*", "/api/public/stories").permitAll()
                // FG-W4-02: the signed consent form (the token in the link is the only credential).
                .requestMatchers(HttpMethod.GET, "/api/public/forms/*").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/forms/*/answers").permitAll()
                // FG-W6-04: payment link page + its Checkout. Kept in lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/pay/*").permitAll()
                .requestMatchers(HttpMethod.POST, "/api/public/pay/*/checkout").permitAll()
                // salon-hub #56: address autocomplete runs on the signup wizard, before
                // the user has an account. Kept in lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/geocode", "/api/public/geocode/**").permitAll()
                // The salon categories both apps offer. Needed by the signup wizard before
                // an account exists and by the customer app before anyone signs in.
                .requestMatchers(HttpMethod.GET, "/api/public/business-categories").permitAll()
                // Read before sign-in by both apps; kept in lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/platform").permitAll()
                .requestMatchers(HttpMethod.GET, "/api/public/geo").permitAll()
                // v1 pricing cards for /for-business; visible plans only. Lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/pricing").permitAll()
                // Operator-edited site content (banners, FAQ, legal, SEO). Lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/content").permitAll()
                // White-label domains, help center, salon tracking ids. Lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/white-label/ask", "/api/public/white-label/resolve",
                        "/api/public/help", "/api/public/integrations/*/tracking").permitAll()
                // Search panel lookups (suggest while typing, city list). Lock-step with PublicRoutes.
                .requestMatchers(HttpMethod.GET, "/api/public/search/suggest", "/api/public/cities").permitAll()

                // #299: reviews + rating summaries are public salon info; submitting a
                // review needs a (client) JWT and is authorised in ReviewService.
                .requestMatchers(HttpMethod.GET, "/api/reviews/**").permitAll()

                // Stripe payment webhook: called server-to-server by Stripe with no JWT.
                // Declared public in PublicRoutes.isPublic(); without a matching entry here
                // the request falls through to .anyRequest().authenticated() and Spring
                // Security 403s it before PaymentService.verifyWebhookEvent (which fails
                // closed on a missing/invalid signature) ever runs.
                // Declared public in PublicRoutes.java; must be mirrored here or Spring
                // Security 403s the request before signature verification ever runs
                // (PaymentService.verifyWebhookEvent, which fails closed).
                .requestMatchers(HttpMethod.POST, "/api/payments/webhook").permitAll()

                // #295: Stripe Billing webhook — same reasoning as the payment webhook
                // above, mirrored here or Spring Security 403s it before
                // SubscriptionWebhookService.verifyWebhookEvent (fails closed) ever runs.
                .requestMatchers(HttpMethod.POST, "/api/subscriptions/webhook").permitAll()

                // #284: a calendar-subscription URL (Google/Apple/Outlook "subscribe by
                // URL") can't send an Authorization header — the long random token in the
                // path IS the credential, verified in CalendarFeedService. Declared public
                // in PublicRoutes.java; must be mirrored here.
                .requestMatchers(HttpMethod.GET, "/api/calendar/feed/*.ics").permitAll()

                // Customer endpoints authorize on the caller's own identity in the
                // controller; they still require a valid CUSTOMER JWT.
                .requestMatchers("/api/customer/**").authenticated()

                .anyRequest().authenticated()
            )
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
            // After the JWT filter: it clears the context for a bearer value that is not a JWT.
            .addFilterAfter(apiKeyAuthFilter, JwtAuthFilter.class);
        return http.build();
    }

    /**
     * #90: {@link JwtAuthFilter} is a {@code @Component} extending {@code OncePerRequestFilter},
     * which Spring Boot would otherwise auto-register with the servlet container in addition
     * to the explicit {@code addFilterBefore} above — two registrations of the same filter,
     * with undefined ordering relative to the Security chain. Disable the container
     * registration; the chain is the only place it runs.
     */
    @Bean
    public FilterRegistrationBean<JwtAuthFilter> jwtAuthFilterRegistration(JwtAuthFilter filter) {
        FilterRegistrationBean<JwtAuthFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }

    /** Same reason as {@link #jwtAuthFilterRegistration}: the chain is the only place it runs. */
    @Bean
    public FilterRegistrationBean<ApiKeyAuthFilter> apiKeyAuthFilterRegistration(ApiKeyAuthFilter filter) {
        FilterRegistrationBean<ApiKeyAuthFilter> reg = new FilterRegistrationBean<>(filter);
        reg.setEnabled(false);
        return reg;
    }
}
