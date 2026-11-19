package com.booksy.platform.web;

import java.net.URI;
import java.util.LinkedHashSet;
import java.util.Set;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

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
    private final String hubDefaultUrl;

    @Autowired
    public RedirectUrlValidator(
            // Reuse the CORS allow-list — the legitimate front-ends are exactly those.
            @Value("${payment.redirect.allowed-origins:${cors.allowed-origins:}}") String allowed,
            // Never a localhost default: a Stripe return that lands on someone's own machine is a
            // dead end for the payer. The fallback is a real page on the public customer site.
            @Value("${payment.redirect.default-url:${app.customer-web-url:https://getbooqi.tech}/activity}") String defaultUrl,
            @Value("${app.hub-url:https://business.getbooqi.tech}") String hubUrl) {
        this.defaultUrl = defaultUrl;
        this.hubDefaultUrl = stripTrailingSlash(hubUrl) + "/";
        for (String o : allowed.split(",")) {
            String t = o.trim();
            if (!t.isEmpty()) allowedOrigins.add(normalizeOrigin(t));
        }
        // The app's own public hosts are always trusted, whatever the CORS list says.
        allowedOrigins.add(normalizeOrigin(defaultUrl));
        allowedOrigins.add(normalizeOrigin(hubUrl));
    }

    public RedirectUrlValidator(String allowed, String defaultUrl) {
        this(allowed, defaultUrl, "https://business.getbooqi.tech");
    }

    private static String stripTrailingSlash(String u) {
        return u.endsWith("/") ? u.substring(0, u.length() - 1) : u;
    }

    /** Like {@link #sanitize(String)} but a bad value falls back to the salon panel, not the customer site. */
    public String sanitizeForHub(String candidate) {
        return sanitize(candidate, hubDefaultUrl);
    }

    /** Appends a query parameter, using {@code ?} or {@code &} as the URL needs. */
    public static String withParam(String url, String keyValue) {
        return url + (url.contains("?") ? "&" : "?") + keyValue;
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
