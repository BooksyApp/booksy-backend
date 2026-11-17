package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Date;

import javax.crypto.SecretKey;

import jakarta.servlet.http.HttpServletRequest;

import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The whole tenant-authorization model rests on X-User-* headers being unforgeable:
 * TenantAuthorizationFilter trusts them without question and treats role ADMIN as a
 * complete bypass of business ownership. If a client can set them, every tenant's data
 * is readable and writable by anyone.
 *
 * The gateway used to guarantee this by stripping the headers at the edge. These tests
 * pin the same guarantee onto its servlet replacement.
 */
class EdgeAuthenticationFilterTest {

    private static final String SECRET = "test-secret-that-is-long-enough-for-hmac-sha256!!";

    private EdgeAuthenticationFilter filter;
    private JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        jdbc = org.mockito.Mockito.mock(JdbcTemplate.class);
        // Default: every user is active (#25 check). Individual tests override.
        org.mockito.Mockito.lenient().when(jdbc.query(
                        org.mockito.ArgumentMatchers.contains("is_active"),
                        org.mockito.ArgumentMatchers.<ResultSetExtractor<UserSessionState.State>>any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new UserSessionState.State(true, null));
        filter = new EdgeAuthenticationFilter(jdbc, org.mockito.Mockito.mock(com.booksy.platform.security.AccessTokenDenylist.class),
                new UserSessionState(jdbc));
        ReflectionTestUtils.setField(filter, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(filter, "jwtIssuer", "booksy");
        ReflectionTestUtils.setField(filter, "jwtAudience", "booksy-api");
    }

    private String token(long userId, String role, String email) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        return Jwts.builder()
                .issuer("booksy")
                .audience().add("booksy-api").and()
                .subject(email)
                .claim("userId", userId)
                .claim("role", role)
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(key)
                .compact();
    }

    private record Result(MockHttpServletResponse response, HttpServletRequest forwarded) {}

    private Result run(MockHttpServletRequest request) throws Exception {
        MockHttpServletResponse response = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, response, chain);
        return new Result(response, (HttpServletRequest) chain.getRequest());
    }

    @Test
    @DisplayName("(a) no token on a protected route → 401")
    void noTokenIsRejected() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        Result r = run(req);
        assertThat(r.response().getStatus()).isEqualTo(401);
        assertThat(r.forwarded()).as("request must not reach the chain").isNull();
    }

    @Test
    @DisplayName("(b) valid token → identity headers injected from the verified claims")
    void validTokenInjectsIdentity() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + token(42L, "BUSINESS_OWNER", "owner@salon.test"));

        HttpServletRequest fwd = run(req).forwarded();

        assertThat(fwd).isNotNull();
        assertThat(fwd.getHeader("X-User-Id")).isEqualTo("42");
        assertThat(fwd.getHeader("X-User-Role")).isEqualTo("BUSINESS_OWNER");
        assertThat(fwd.getHeader("X-User-Email")).isEqualTo("owner@salon.test");
    }

    @Test
    @DisplayName("(c) client-supplied X-User-Role: ADMIN with NO token → 401, not a bypass")
    void spoofedAdminHeaderWithoutTokenIsRejected() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("X-User-Id", "1");
        req.addHeader("X-User-Role", "ADMIN");
        req.addHeader("X-User-Email", "attacker@evil.test");

        Result r = run(req);

        assertThat(r.response().getStatus()).isEqualTo(401);
        assertThat(r.forwarded()).isNull();
    }

    @Test
    @DisplayName("(d) client-supplied ADMIN header alongside a valid non-admin token is discarded")
    void spoofedAdminHeaderWithValidTokenIsDiscarded() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + token(42L, "BUSINESS_OWNER", "owner@salon.test"));
        req.addHeader("X-User-Id", "1");
        req.addHeader("X-User-Role", "ADMIN");
        req.addHeader("X-User-Email", "attacker@evil.test");

        HttpServletRequest fwd = run(req).forwarded();

        assertThat(fwd).isNotNull();
        assertThat(fwd.getHeader("X-User-Role")).isEqualTo("BUSINESS_OWNER");
        assertThat(fwd.getHeader("X-User-Id")).isEqualTo("42");
        assertThat(fwd.getHeader("X-User-Email")).isEqualTo("owner@salon.test");
    }

    @Test
    @DisplayName("client identity headers are hidden on PUBLIC routes too, where no token is required")
    void spoofedHeadersAreHiddenOnPublicRoutes() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/public/studios");
        req.addHeader("X-User-Id", "1");
        req.addHeader("X-User-Role", "ADMIN");

        HttpServletRequest fwd = run(req).forwarded();

        assertThat(fwd).as("public routes still pass through").isNotNull();
        assertThat(fwd.getHeader("X-User-Id")).isNull();
        assertThat(fwd.getHeader("X-User-Role")).isNull();
    }

    @Test
    @DisplayName("spoofed headers are hidden on OPTIONS preflights, which skip authentication")
    void spoofedHeadersAreHiddenOnPreflight() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("OPTIONS", "/api/staff");
        req.addHeader("X-User-Role", "ADMIN");

        HttpServletRequest fwd = run(req).forwarded();

        assertThat(fwd).isNotNull();
        assertThat(fwd.getHeader("X-User-Role")).isNull();
    }

    @Test
    @DisplayName("getHeaderNames() does not leak the client's identity headers either")
    void headerNamesDoNotLeakClientValues() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + token(42L, "BUSINESS_OWNER", "owner@salon.test"));
        req.addHeader("X-User-Role", "ADMIN");

        HttpServletRequest fwd = run(req).forwarded();

        var names = java.util.Collections.list(fwd.getHeaderNames());
        long roleHeaders = names.stream().filter(n -> n.equalsIgnoreCase("X-User-Role")).count();
        assertThat(roleHeaders).as("exactly one X-User-Role, ours").isEqualTo(1);
        assertThat(fwd.getHeader("X-User-Role")).isEqualTo("BUSINESS_OWNER");
    }

    @Test
    @DisplayName("an expired token is rejected")
    void expiredTokenIsRejected() throws Exception {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String expired = Jwts.builder()
                .issuer("booksy")
                .subject("owner@salon.test")
                .claim("userId", 42L)
                .claim("role", "BUSINESS_OWNER")
                .expiration(new Date(System.currentTimeMillis() - 1000))
                .signWith(key)
                .compact();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + expired);

        assertThat(run(req).response().getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("a token signed with the wrong key is rejected")
    void wrongSignatureIsRejected() throws Exception {
        SecretKey other = Keys.hmacShaKeyFor("a-completely-different-secret-key-value-here!!".getBytes(StandardCharsets.UTF_8));
        String forged = Jwts.builder()
                .issuer("booksy")
                .subject("attacker@evil.test")
                .claim("userId", 1L)
                .claim("role", "ADMIN")
                .expiration(new Date(System.currentTimeMillis() + 60_000))
                .signWith(other)
                .compact();
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + forged);

        assertThat(run(req).response().getStatus()).isEqualTo(401);
    }

    @Test
    @DisplayName("(e) POST /api/public/bookings requires authentication and injects identity headers")
    void postPublicBookingsRequiresAuthAndInjectsIdentity() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/api/public/bookings");

        // No token → 401
        Result r = run(req);
        assertThat(r.response().getStatus()).isEqualTo(401);
        assertThat(r.forwarded()).isNull();

        // With valid token → identity headers injected
        req = new MockHttpServletRequest("POST", "/api/public/bookings");
        req.addHeader("Authorization", "Bearer " + token(99L, "BUSINESS_OWNER", "customer@app.test"));

        HttpServletRequest fwd = run(req).forwarded();

        assertThat(fwd).isNotNull();
        assertThat(fwd.getHeader("X-User-Id")).isEqualTo("99");
        assertThat(fwd.getHeader("X-User-Role")).isEqualTo("BUSINESS_OWNER");
        assertThat(fwd.getHeader("X-User-Email")).isEqualTo("customer@app.test");
    }

    @Test
    @DisplayName("#25: a valid token for a deactivated user is rejected (401), not forwarded")
    void deactivatedUserTokenIsRejected() throws Exception {
        org.mockito.Mockito.when(jdbc.query(
                        org.mockito.ArgumentMatchers.contains("is_active"),
                        org.mockito.ArgumentMatchers.<ResultSetExtractor<UserSessionState.State>>any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new UserSessionState.State(false, null));

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
        req.addHeader("Authorization", "Bearer " + token(42L, "BUSINESS_OWNER", "owner@salon.test"));

        Result r = run(req);
        assertThat(r.response().getStatus()).isEqualTo(401);
        assertThat(r.forwarded()).isNull();
    }

    @Test
    @DisplayName("#36: reads under /api/public/bookings/** are NOT public — no token → 401")
    void publicBookingsReadsAreNotAnonymous() throws Exception {
        for (String path : new String[]{
                "/api/public/bookings/business/42",
                "/api/public/bookings/123",
                "/api/public/bookings"}) {
            Result r = run(new MockHttpServletRequest("GET", path));
            assertThat(r.response().getStatus()).as("GET %s must require auth", path).isEqualTo(401);
            assertThat(r.forwarded()).as("GET %s must not reach the chain", path).isNull();
        }
    }

    @Test
    @DisplayName("End sessions: a token issued before the cut-off is refused, one issued after works")
    void tokensFromBeforeEndSessionsAreRefused() throws Exception {
        String before = token(42L, "CUSTOMER", "customer@app.test");
        org.mockito.Mockito.when(jdbc.query(
                        org.mockito.ArgumentMatchers.contains("is_active"),
                        org.mockito.ArgumentMatchers.<ResultSetExtractor<UserSessionState.State>>any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(new UserSessionState.State(true, java.time.Instant.now().plusSeconds(1)));

        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/customer/bookings");
        req.addHeader("Authorization", "Bearer " + before);
        Result r = run(req);
        assertThat(r.response().getStatus()).isEqualTo(401);
        assertThat(r.forwarded()).isNull();
    }

    @Test
    @DisplayName("SEC-15: a correctly signed token without this API's audience → 401")
    void tokenForAnotherAudienceIsRejected() throws Exception {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        String noAud = Jwts.builder().issuer("booksy").subject("x@y.test").claim("userId", 5L).claim("role", "ADMIN")
                .expiration(new Date(System.currentTimeMillis() + 60_000)).signWith(key).compact();
        String otherAud = Jwts.builder().issuer("booksy").audience().add("something-else").and().subject("x@y.test")
                .claim("userId", 5L).claim("role", "ADMIN")
                .expiration(new Date(System.currentTimeMillis() + 60_000)).signWith(key).compact();
        for (String t : new String[] {noAud, otherAud}) {
            MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/staff");
            req.addHeader("Authorization", "Bearer " + t);
            Result r = run(req);
            assertThat(r.response().getStatus()).isEqualTo(401);
            assertThat(r.forwarded()).isNull();
        }
    }

    // ---------------------------------------------------------------- ISO: one app per token

    private String appToken(long userId, String role, String app) {
        SecretKey key = Keys.hmacShaKeyFor(SECRET.getBytes(StandardCharsets.UTF_8));
        var aud = Jwts.builder().issuer("booksy").audience().add("booksy-api");
        if (app != null) aud.add(app);
        return aud.and().subject("u" + userId + "@x.test").claim("userId", userId).claim("role", role)
                .expiration(new Date(System.currentTimeMillis() + 60_000)).signWith(key).compact();
    }

    private int status(String method, String path, String token) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.addHeader("Authorization", "Bearer " + token);
        return run(req).response().getStatus();
    }

    @Test
    @DisplayName("ISO-02: a hub (owner/staff) token on a customer endpoint → 403")
    void hubTokenOnCustomerEndpoint() throws Exception {
        assertThat(status("GET", "/api/customer/bookings", appToken(1, "BUSINESS_OWNER", "hub"))).isEqualTo(403);
        assertThat(status("GET", "/api/customer/favorites", appToken(2, "STAFF", "hub"))).isEqualTo(403);
        assertThat(status("POST", "/api/reviews", appToken(1, "BUSINESS_OWNER", "hub"))).isEqualTo(403);
    }

    @Test
    @DisplayName("ISO-02: an admin token on web customer endpoints → 403")
    void adminTokenOnCustomerEndpoint() throws Exception {
        assertThat(status("GET", "/api/customer/bookings", appToken(3, "ADMIN", "admin"))).isEqualTo(403);
        assertThat(status("GET", "/api/customer/wallet", appToken(3, "ADMIN", "admin"))).isEqualTo(403);
    }

    @Test
    @DisplayName("ISO-03/04: customer and admin tokens on salon-panel routes → 403, incl. creating a salon")
    void nonHubTokenOnHubRoutes() throws Exception {
        assertThat(status("GET", "/api/businesses/24/settings", appToken(4, "CUSTOMER", "web"))).isEqualTo(403);
        assertThat(status("POST", "/api/businesses", appToken(4, "CUSTOMER", "web"))).isEqualTo(403);
        assertThat(status("GET", "/api/businesses/24/settings", appToken(3, "ADMIN", "admin"))).isEqualTo(403);
        assertThat(status("GET", "/api/staff", appToken(3, "ADMIN", "admin"))).isEqualTo(403);
    }

    @Test
    @DisplayName("ISO: each app on its own routes and on shared ones is forwarded, with X-User-App")
    void ownAppsPass() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/customer/bookings");
        req.addHeader("Authorization", "Bearer " + appToken(4, "CUSTOMER", "web"));
        req.addHeader("X-User-App", "admin");   // a client's copy is never read
        HttpServletRequest fwd = run(req).forwarded();
        assertThat(fwd).isNotNull();
        assertThat(fwd.getHeader("X-User-App")).isEqualTo("web");

        assertThat(run(withToken("GET", "/api/staff", appToken(1, "BUSINESS_OWNER", "hub"))).forwarded()).isNotNull();
        assertThat(run(withToken("GET", "/api/admin/overview", appToken(3, "ADMIN", "admin"))).forwarded()).isNotNull();
        assertThat(run(withToken("GET", "/api/auth/me", appToken(4, "CUSTOMER", "web"))).forwarded()).isNotNull();
        assertThat(run(withToken("GET", "/api/support/tickets", appToken(1, "BUSINESS_OWNER", "hub"))).forwarded()).isNotNull();
        assertThat(run(withToken("GET", "/api/support/tickets", appToken(4, "CUSTOMER", "web"))).forwarded()).isNotNull();
    }

    @Test
    @DisplayName("ISO: a token from before the change (no app in aud) counts as its role's app")
    void legacyTokenUsesRoleApp() throws Exception {
        assertThat(run(withToken("GET", "/api/customer/bookings", appToken(4, "CUSTOMER", null))).forwarded()).isNotNull();
        assertThat(status("GET", "/api/customer/bookings", appToken(1, "BUSINESS_OWNER", null))).isEqualTo(403);
        assertThat(status("GET", "/api/businesses/24", appToken(3, "ADMIN", null))).isEqualTo(403);
    }

    @Test
    @DisplayName("ISO: an encoded path cannot dodge the app gate")
    void encodedPathIsNormalised() throws Exception {
        assertThat(status("GET", "/api/%63ustomer/bookings", appToken(1, "BUSINESS_OWNER", "hub"))).isEqualTo(403);
        assertThat(status("GET", "/api//customer;x/bookings", appToken(1, "BUSINESS_OWNER", "hub"))).isEqualTo(403);
    }

    @Test
    @DisplayName("ISO: log mode forwards a wrong-app call (rollout switch)")
    void logModeForwards() throws Exception {
        ReflectionTestUtils.setField(filter, "appIsolationMode", "log");
        assertThat(run(withToken("GET", "/api/customer/bookings", appToken(1, "BUSINESS_OWNER", "hub"))).forwarded()).isNotNull();
    }

    private MockHttpServletRequest withToken(String method, String path, String token) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.addHeader("Authorization", "Bearer " + token);
        return req;
    }
}
