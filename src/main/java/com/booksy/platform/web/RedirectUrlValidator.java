package com.booksy.platform.web;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Allow-lists caller-supplied redirect targets (#39).
 *
 * The Stripe checkout endpoint took {@code successUrl}/{@code cancelUrl} as free-form
 * request params and handed them straight to Stripe — an open redirect off a trusted
 * Stripe session. This clamps any such URL to a configured set of trusted origins,
 * falling back to a safe default when the origin is not allowed (or the value is junk).
 */
@Component
@Slf4j
public class RedirectUrlValidator {

    private final Set<String> allowedOrigins = new LinkedHashSet<>();
    private final String defaultUrl;

    public RedirectUrlValidator(
            // Reuse the CORS allow-list — the legitimate front-ends are exactly those.
            @Value("${payment.redirect.allowed-origins:${cors.allowed-origins:}}") String allowed,
            @Value("${payment.redirect.default-url:http://localhost:5173/calendar}") String defaultUrl) {
        this.defaultUrl = defaultUrl;
        for (String o : allowed.split(",")) {
            String t = o.trim();
            if (!t.isEmpty()) allowedOrigins.add(normalizeOrigin(t));
        }
    }

    /** Returns {@code candidate} if its origin is allow-listed, otherwise {@code fallback}. */
    public String sanitize(String candidate, String fallback) {
        String safeFallback = (fallback != null && isAllowed(fallback)) ? fallback : defaultUrl;
        if (candidate == null || candidate.isBlank()) return safeFallback;
        if (isAllowed(candidate)) return candidate;
        log.warn("Rejected redirect URL with untrusted origin: {}", candidate);
        return safeFallback;
    }

    public String sanitize(String candidate) {
        return sanitize(candidate, defaultUrl);
    }

    boolean isAllowed(String url) {
        try {
            URI u = URI.create(url.trim());
            if (u.getScheme() == null || u.getHost() == null) return false;
            return allowedOrigins.contains(originOf(u));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static String normalizeOrigin(String origin) {
        try {
            return originOf(URI.create(origin));
        } catch (RuntimeException e) {
            return origin.toLowerCase();
        }
    }

    private static String originOf(URI u) {
        String scheme = u.getScheme().toLowerCase();
        String host = u.getHost().toLowerCase();
        int port = u.getPort();
        return port == -1 ? scheme + "://" + host : scheme + "://" + host + ":" + port;
    }
}
