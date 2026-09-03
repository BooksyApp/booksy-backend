package com.booksy.platform.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Edge authentication — the servlet replacement for the api-gateway's
 * AuthenticationGatewayFilter, which was a reactive Spring Cloud Gateway GlobalFilter.
 *
 * Spring Cloud Gateway existed to proxy to other processes; with everything in one app
 * there is nothing left to proxy, so the gateway is deleted and only its four real
 * concerns survive: this filter, {@link com.booksy.platform.ratelimit.RateLimitFilter},
 * CORS, and response compression (which is plain server config).
 *
 * For every request it:
 *   1. Hides any client-supplied X-User-* headers (anti-spoofing) by wrapping the request.
 *   2. Lets public routes through unauthenticated (see {@link PublicRoutes}).
 *   3. Requires a valid JWT on every other route, returning 401 otherwise.
 *   4. Injects X-User-Id / X-User-Role / X-User-Email from the verified claims.
 *
 * Point 1 is the load-bearing one. TenantAuthorizationFilter trusts those headers without
 * question and treats role ADMIN as a complete bypass of tenant ownership, so if a client
 * could set them, `curl -H "X-User-Role: ADMIN"` would read and write every tenant's data.
 * The request is wrapped on EVERY path, including public ones and OPTIONS preflights, so
 * there is no route through this filter that leaves client headers visible.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)   // after CORS (+0) and rate limiting (+10)
public class EdgeAuthenticationFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(EdgeAuthenticationFilter.class);

    public static final String USER_ID_HEADER = "X-User-Id";
    public static final String USER_ROLE_HEADER = "X-User-Role";
    public static final String USER_EMAIL_HEADER = "X-User-Email";

    @Value("${jwt.secret:local-dev-only-secret-change-in-prod!!}")
    private String jwtSecret;

    @Value("${jwt.issuer:booksy}")
    private String jwtIssuer;

    private volatile SecretKey key;

    private SecretKey signingKey() {
        SecretKey k = key;
        if (k == null) {
            synchronized (this) {
                k = key;
                if (k == null) {
                    k = key = Keys.hmacShaKeyFor(jwtSecret.getBytes(StandardCharsets.UTF_8));
                }
            }
        }
        return k;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {

        String path = request.getRequestURI();
        String method = request.getMethod();

        // Wrapping unconditionally is what makes the anti-spoofing hold: from here on the
        // client's own X-User-* values are unreadable no matter which branch we take.
        IdentityHeaderRequestWrapper wrapped = new IdentityHeaderRequestWrapper(request);

        // CORS preflights carry no credentials by design and must never be challenged;
        // a 401 here would break every cross-origin call from the dashboard.
        if ("OPTIONS".equalsIgnoreCase(method)) {
            chain.doFilter(wrapped, response);
            return;
        }

        if (PublicRoutes.isPublic(method, path)) {
            chain.doFilter(wrapped, response);
            return;
        }

        String authHeader = request.getHeader("Authorization");
        if (authHeader == null || !authHeader.startsWith("Bearer ")) {
            unauthorized(response, path, "Missing bearer token");
            return;
        }

        final Claims claims;
        try {
            claims = Jwts.parser()
                    .verifyWith(signingKey())
                    .requireIssuer(jwtIssuer)
                    .build()
                    .parseSignedClaims(authHeader.substring(7))
                    .getPayload();
        } catch (Exception e) {
            unauthorized(response, path, "Invalid or expired token");
            return;
        }

        Object userId = claims.get("userId");
        String role = claims.get("role", String.class);
        String email = claims.getSubject();

        if (userId != null) wrapped.putIdentity(USER_ID_HEADER, String.valueOf(userId));
        if (role != null) wrapped.putIdentity(USER_ROLE_HEADER, role);
        if (email != null) wrapped.putIdentity(USER_EMAIL_HEADER, email);

        chain.doFilter(wrapped, response);
    }

    private void unauthorized(HttpServletResponse response, String path, String reason) throws IOException {
        log.debug("401 {} — {}", path, reason);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Authentication required\"}");
    }
}
