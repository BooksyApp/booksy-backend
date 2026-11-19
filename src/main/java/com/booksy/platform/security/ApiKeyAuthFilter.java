package com.booksy.platform.security;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import io.github.bucket4j.Refill;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * FG-W5-11: authenticates {@code /api/v1/ext/**} with {@code Authorization: Bearer bqk_...}.
 *
 * <ul>
 *   <li>It acts on that path prefix only. Everywhere else it does nothing, so an API key is just an
 *       unparseable bearer value to the JWT filters and a 401 on every hub, customer and admin route.</li>
 *   <li>A JWT on the open API is refused: it is not a key.</li>
 *   <li>The salon comes from the stored key, never from the request. The principal is put in a request
 *       attribute for the controller; the only authority granted is ROLE_API_KEY.</li>
 *   <li>Each key has its own token bucket (per minute), so one noisy integration cannot starve another.</li>
 * </ul>
 */
@Component
public class ApiKeyAuthFilter extends OncePerRequestFilter {

    public static final String PRINCIPAL_ATTR = "booqi.apiKeyPrincipal";
    static final String PREFIX = "/api/v1/ext";
    public static final String KEY_PREFIX = "bqk_";

    private final ApiKeyAuthenticator authenticator;
    private final Cache<java.util.UUID, Bucket> buckets = Caffeine.newBuilder()
            .maximumSize(50_000)
            .expireAfterAccess(Duration.ofMinutes(10))
            .build();

    @Value("${integration.api.rate-limit-per-minute:120}")
    private int perMinute = 120;

    public ApiKeyAuthFilter(Optional<ApiKeyAuthenticator> authenticator) {
        this.authenticator = authenticator.orElse(null);
    }

    static boolean isFeed(String path) {
        return path.startsWith(PREFIX + "/feed/");
    }

    static boolean applies(String path) {
        return path.equals(PREFIX) || path.startsWith(PREFIX + "/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (!applies(request.getRequestURI()) || "OPTIONS".equalsIgnoreCase(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        // Whatever an earlier filter decided, this surface is key-only.
        SecurityContextHolder.clearContext();

        String header = request.getHeader("Authorization");
        String rawKey = header != null && header.startsWith("Bearer ") ? header.substring(7).trim() : null;
        if (rawKey == null && "GET".equalsIgnoreCase(request.getMethod()) && isFeed(request.getRequestURI())) {
            // Google Sheets IMPORTDATA and similar cannot send headers: the data feeds (read-only) accept ?api_key=.
            rawKey = request.getParameter("api_key");
            rawKey = rawKey == null ? null : rawKey.trim();
        }
        if (rawKey == null || !rawKey.startsWith(KEY_PREFIX) || authenticator == null) {
            reject(response, 401, "A valid API key is required: Authorization: Bearer <key>");
            return;
        }
        Optional<ApiKeyPrincipal> principal = authenticator.authenticate(rawKey);
        if (principal.isEmpty()) {
            reject(response, 401, "A valid API key is required: Authorization: Bearer <key>");
            return;
        }
        ApiKeyPrincipal p = principal.get();

        Bucket bucket = buckets.get(p.keyId(), k -> Bucket.builder()
                .addLimit(Bandwidth.classic(perMinute, Refill.greedy(perMinute, Duration.ofMinutes(1))))
                .build());
        ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
        response.setHeader("X-RateLimit-Limit", String.valueOf(perMinute));
        response.setHeader("X-RateLimit-Remaining", String.valueOf(probe.getRemainingTokens()));
        if (!probe.isConsumed()) {
            long wait = Math.max(1, Duration.ofNanos(probe.getNanosToWaitForRefill()).toSeconds());
            response.setHeader("Retry-After", String.valueOf(wait));
            reject(response, 429, "Rate limit exceeded for this API key");
            return;
        }

        request.setAttribute(PRINCIPAL_ATTR, p);
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                "apikey:" + p.keyId(), null, List.of(new SimpleGrantedAuthority("ROLE_API_KEY"))));
        try {
            chain.doFilter(request, response);
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":" + status + ",\"error\":\""
                + (status == 429 ? "Too Many Requests" : "Unauthorized") + "\",\"message\":\"" + message + "\"}");
    }
}
