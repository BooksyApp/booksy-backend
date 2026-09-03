package com.booksy.platform.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.crypto.SecretKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Populates the Spring Security context from the Bearer token, so `.authenticated()`
 * and role checks work. Replaces the two identical copies auth-service and
 * booking-service each carried.
 *
 * This does parse the token a second time — {@link EdgeAuthenticationFilter} already
 * verified it. The duplication is deliberate: the edge filter runs ahead of the Spring
 * Security chain and anything it put in the SecurityContext would be overwritten by
 * SecurityContextHolderFilter when the chain starts. Two HMAC verifications per request
 * is not a cost worth contorting the design to avoid.
 *
 * Unlike the edge filter this one never rejects: a missing or bad token simply leaves the
 * context anonymous and the authorization rules decide.
 */
@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    @Value("${jwt.secret:local-dev-only-secret-change-in-prod!!}")
    private String jwtSecret;

    @Value("${jwt.issuer:booksy}")
    private String jwtIssuer;

    private final AccessTokenDenylist denylist;   // #75/#77

    public JwtAuthFilter(AccessTokenDenylist denylist) {
        this.denylist = denylist;
    }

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
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        String authHeader = request.getHeader("Authorization");
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            String token = authHeader.substring(7);
            try {
                SecretKey key = signingKey();
                Claims claims = Jwts.parser().verifyWith(key).requireIssuer(jwtIssuer).build()
                        .parseSignedClaims(token).getPayload();
                if (denylist.isRevoked(claims.getId())) {   // #75/#77
                    SecurityContextHolder.clearContext();
                    filterChain.doFilter(request, response);
                    return;
                }
                String role = claims.get("role", String.class);
                List<SimpleGrantedAuthority> authorities = role != null
                        ? List.of(new SimpleGrantedAuthority("ROLE_" + role))
                        : List.of();
                UsernamePasswordAuthenticationToken auth =
                        new UsernamePasswordAuthenticationToken(claims.getSubject(), null, authorities);
                SecurityContextHolder.getContext().setAuthentication(auth);
            } catch (Exception e) {
                SecurityContextHolder.clearContext();
            }
        }
        filterChain.doFilter(request, response);
    }
}
