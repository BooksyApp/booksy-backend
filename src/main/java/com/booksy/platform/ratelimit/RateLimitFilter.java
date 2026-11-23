package com.booksy.platform.ratelimit;

import java.io.IOException;
import java.time.Duration;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.booksy.platform.security.EdgeAuthenticationFilter;

/**
 * Replaces the gateway's Redis-backed RequestRateLimiter.
 *
 * The gateway ran a Lua token bucket in Redis because several gateway replicas had to
 * share counters. One process needs no such thing, so the buckets live in the JVM and
 * Redis leaves the request critical path entirely. Rates are unchanged; burst behaviour
 * is close but not byte-identical to the Lua implementation.
 *
 * If this is ever scaled past a single instance, swap the bucket store for
 * bucket4j-redis — the keying below stays the same.
 */
@Component
// After EdgeAuthenticationFilter (+20), before TenantAuthorizationFilter (+30): the
// request is now wrapped so X-User-Id is the VERIFIED subject and the client's own
// copy is hidden (#26). An unauthenticated request to a protected route has already
// been 401'd by edge auth and never reaches here.
@Order(Ordered.HIGHEST_PRECEDENCE + 25)
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimitProperties props;
    // #78: bounded so a flood of distinct keys can't exhaust the heap. Idle buckets
    // are evicted after 10 min; a returning client just gets a fresh (full) bucket.
    private final Cache<String, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterAccess(Duration.ofMinutes(10))
            .build();

    @org.springframework.beans.factory.annotation.Value("${rate-limit.trust-forwarded-for:true}")
    private boolean trustForwardedFor;

    public RateLimitFilter(RateLimitProperties props) {
        this.props = props;
    }

    private enum Tier { AUTH, PUBLIC, API }

    private static Tier tierFor(String path) {
        // #84: the register / login-alias endpoints live under /api/public/auth/ but
        // must use the strict AUTH bucket, not the loose PUBLIC one — the 409 on a
        // taken email is an enumeration oracle and needs the tighter throttle.
        // Anonymous ticket creation and the signed-link thread get the same strict bucket: a
        // form that sends us (and the requester) email is the cheapest thing here to abuse.
        if (path.startsWith("/api/auth/") || path.startsWith("/api/public/auth/")
                || path.startsWith("/api/public/support/") || path.equals("/api/public/salon-interest")) return Tier.AUTH;
        if (path.startsWith("/api/public/")) return Tier.PUBLIC;
        return Tier.API;
    }

    private RateLimitProperties.Bucket configFor(Tier tier) {
        return switch (tier) {
            case AUTH -> props.getAuth();
            case PUBLIC -> props.getPublic();
            case API -> props.getApi();
        };
    }

    private Bucket bucket(String key, RateLimitProperties.Bucket cfg) {
        return buckets.get(key, k -> Bucket.builder()
                .addLimit(Bandwidth.classic(cfg.getBurst(),
                        Refill.greedy(cfg.getReplenishPerSecond(), Duration.ofSeconds(1))))
                .build());
    }

    /**
     * Auth and public traffic is keyed by IP (the caller is anonymous). Authenticated API
     * traffic is keyed by the verified user, falling back to IP.
     *
     * This filter runs AFTER EdgeAuthenticationFilter, so {@code X-User-Id} on the wrapped
     * request is the signature-verified subject and any client-supplied copy is hidden.
     * That closes #26: previously this ran first and read the raw client header, letting an
     * attacker rotate fake ids to evade limits or spend a victim's bucket with a bogus id.
     */
    private String keyFor(Tier tier, HttpServletRequest request) {
        if (tier == Tier.API) {
            String userId = request.getHeader(EdgeAuthenticationFilter.USER_ID_HEADER);
            if (userId != null && !userId.isBlank()) return "user:" + userId;
        }
        return "ip:" + clientIp(request);
    }

    private static final int INTERNAL_MULTIPLIER = 25;
    private static final java.util.regex.Pattern IP_LITERAL =
            java.util.regex.Pattern.compile("^[0-9.]+$|^[0-9a-fA-F:]+$");

    private Bucket internalBucket(String key, RateLimitProperties.Bucket cfg) {
        return buckets.get("internal|" + key, k -> Bucket.builder()
                .addLimit(Bandwidth.classic((long) cfg.getBurst() * INTERNAL_MULTIPLIER,
                        Refill.greedy((long) cfg.getReplenishPerSecond() * INTERNAL_MULTIPLIER, Duration.ofSeconds(1))))
                .build());
    }

    /** Loopback or a private-network address (never resolves names: literals only). */
    static boolean isInternal(String ip) {
        if (ip == null || !IP_LITERAL.matcher(ip).matches()) return false;
        try {
            java.net.InetAddress a = java.net.InetAddress.getByName(ip);
            return a.isLoopbackAddress() || a.isSiteLocalAddress();
        } catch (java.net.UnknownHostException e) {
            return false;
        }
    }

    private String clientIp(HttpServletRequest request) {
        String xff = trustForwardedFor ? request.getHeader("X-Forwarded-For") : null;
        if (xff != null && !xff.isBlank()) {
            int comma = xff.indexOf(',');
            return (comma > 0 ? xff.substring(0, comma) : xff).trim();
        }
        String remote = request.getRemoteAddr();
        return remote != null ? remote : "unknown";
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String path = request.getRequestURI();

        // Preflights and the container healthcheck must never be throttled.
        if (!props.isEnabled()
                || "OPTIONS".equalsIgnoreCase(request.getMethod())
                || path.equals("/actuator/health")
                || !path.startsWith("/api/")) {
            chain.doFilter(request, response);
            return;
        }

        Tier tier = tierFor(path);
        RateLimitProperties.Bucket cfg = configFor(tier);
        String key = tier + "|" + keyFor(tier, request);

        // The public site renders salon pages on its server and calls this API over the
        // private network, without X-Forwarded-For, so every visitor's page render shared ONE
        // per-IP bucket (20/s, burst 30 — about five salon pages a second for the whole
        // site, and a search-engine crawl would exhaust it). Callers on the private network
        // get a much larger bucket instead; sign-in/registration stay strict for everyone.
        // The API port is not published (only Caddy and the web container reach it), and
        // Caddy always sets X-Forwarded-For, so public traffic is never "internal".
        boolean internal = tier != Tier.AUTH && isInternal(clientIp(request));
        Bucket b = internal ? internalBucket(key, cfg) : bucket(key, cfg);

        if (b.tryConsume(1)) {
            chain.doFilter(request, response);
            return;
        }

        response.setStatus(429);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":429,\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded\"}");
    }
}
