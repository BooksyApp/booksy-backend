package com.booksy.platform.ratelimit;

import com.booksy.platform.security.EdgeAuthenticationFilter;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.Refill;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Duration;
import java.time.Duration;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;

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
        if (path.startsWith("/api/auth/") || path.startsWith("/api/public/auth/")) return Tier.AUTH;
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

        if (bucket(key, cfg).tryConsume(1)) {
            chain.doFilter(request, response);
            return;
        }

        response.setStatus(429);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":429,\"error\":\"Too Many Requests\",\"message\":\"Rate limit exceeded\"}");
    }
}
