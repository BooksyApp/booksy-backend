package com.booksy.platform.security;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import javax.crypto.SecretKey;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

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
    /** ISO: the app the token was issued for (web | hub | admin). */
    public static final String USER_APP_HEADER = "X-User-App";
    public static final String USER_EMAIL_HEADER = "X-User-Email";

    @Value("${jwt.secret:local-dev-only-secret-change-in-prod!!}")
    private String jwtSecret;

    @Value("${jwt.issuer:booksy}")
    private String jwtIssuer;

    // SEC-15: every access token carries this audience (JwtService); a token minted for
    // anything else with the same key is not a sign-in to this API.
    @Value("${jwt.audience:booksy-api}")
    private String jwtAudience;

    /** ISO: "enforce" (default) refuses a token on another app's routes; "log" only logs it. */
    @Value("${security.app-isolation:enforce}")
    private String appIsolationMode = "enforce";

    private volatile SecretKey key;

    // #25: a valid signature is not enough — a deactivated / fired user's token must
    // stop working before its 24h expiry. Re-check users.is_active on every request,
    // cached briefly so it costs one small query per user per minute, not per request.
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    /** Resolves the token's public userId; null in unit tests (numeric claims still work). */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.ids.api.PublicIds publicIds;
    private final AccessTokenDenylist denylist;   // #75/#77

    private final UserSessionState sessions;

    public EdgeAuthenticationFilter(org.springframework.jdbc.core.JdbcTemplate jdbc, AccessTokenDenylist denylist,
                                    UserSessionState sessions) {
        this.jdbc = jdbc;
        this.denylist = denylist;
        this.sessions = sessions;
    }

    /** Null when the token is fine; otherwise why it is refused. */
    private String refusal(long userId, java.util.Date issuedAt) {
        UserSessionState.State st;
        try {
            st = sessions.of(userId);
        } catch (Exception e) {
            log.warn("session check failed for user {} — allowing this request: {}", userId, e.toString());
            return null;
        }
        if (!st.active()) return "User account is not active";
        // "End all sessions": a token issued at or before the cut-off is dead. JWT iat has
        // whole-second precision, hence the comparison in seconds.
        // A token with no issue time cannot show it is newer than the cut-off, so it goes too.
        if (st.validAfter() != null && (issuedAt == null
                || issuedAt.toInstant().getEpochSecond() <= st.validAfter().getEpochSecond())) {
            return "Session ended";
        }
        return null;
    }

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

        // #75/#77: a revoked (logged-out) token is dead even though its signature verifies.
        if (!JwtAudience.accepts(claims, jwtAudience)) {
            unauthorized(response, path, "Wrong token audience");
            return;
        }

        if (denylist.isRevoked(claims.getId())) {
            unauthorized(response, path, "Token revoked");
            return;
        }

        Object userId = claims.get("userId");
        String role = claims.get("role", String.class);
        String email = claims.getSubject();

        // #25: reject a token whose user has since been deactivated.
        Long internalUserId = null;
        if (userId != null) {
            Long resolved = TokenIdentity.internalId(userId, com.booksy.platform.ids.api.PublicIdKind.USER, publicIds);
            if (resolved == null) {
                unauthorized(response, path, "Malformed identity in token");
                return;
            }
            long uid = resolved;
            internalUserId = resolved;
            String refused = refusal(uid, claims.getIssuedAt());
            if (refused != null) {
                unauthorized(response, path, refused);
                return;
            }
        }

        // ISO-01..05: a token works only in the app it was issued for (customer APIs need a web
        // token, the salon panel a hub token, the back office an admin token).
        String app = AppAudience.of(claims);
        String normalized;
        try {
            normalized = TenantAuthorizationFilter.normalizePath(path);
        } catch (RuntimeException e) {
            normalized = null;
        }
        java.util.Set<String> allowed = normalized == null ? java.util.Set.of() : AppAudience.allowedFor(method, normalized);
        if (app == null || !allowed.contains(app)) {
            log.info("app_isolation_denied method={} path={} role={} app={} mode={}",
                    method, normalized, role, app, appIsolationMode);
            if (!"log".equalsIgnoreCase(appIsolationMode)) {
                wrongApp(response);
                return;
            }
        }
        if (app != null) wrapped.putIdentity(USER_APP_HEADER, app);

        // The trusted header always carries the INTERNAL id (UUID phase 2: the claim is public).
        if (internalUserId != null) wrapped.putIdentity(USER_ID_HEADER, String.valueOf(internalUserId));
        if (role != null) wrapped.putIdentity(USER_ROLE_HEADER, role);
        if (email != null) wrapped.putIdentity(USER_EMAIL_HEADER, email);

        chain.doFilter(wrapped, response);
    }

    private void wrongApp(HttpServletResponse response) throws IOException {
        response.setStatus(HttpServletResponse.SC_FORBIDDEN);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":403,\"error\":\"Forbidden\",\"code\":\"WRONG_APP\","
                + "\"message\":\"This sign-in is for a different booqi app\"}");
    }

    private void unauthorized(HttpServletResponse response, String path, String reason) throws IOException {
        log.debug("401 {} — {}", path, reason);
        response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
        response.setContentType("application/json");
        response.getWriter().write("{\"status\":401,\"error\":\"Unauthorized\",\"message\":\"Authentication required\"}");
    }
}
