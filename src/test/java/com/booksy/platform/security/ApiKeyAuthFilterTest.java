package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.servlet.FilterChain;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

/** FG-W5-11: the open API is key-only, scoped to the key's salon, and rate-limited per key. */
class ApiKeyAuthFilterTest {

    private static final UUID KEY = UUID.randomUUID();
    private static final String GOOD = "bqk_goodkey";

    private final ApiKeyAuthenticator authenticator = raw -> GOOD.equals(raw)
            ? Optional.of(new ApiKeyPrincipal(KEY, 42L, Set.of("read:bookings")))
            : Optional.empty();

    private MockHttpServletResponse call(ApiKeyAuthFilter filter, String path, String auth, AtomicInteger chained,
                                         MockHttpServletRequest[] seen) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        req.setRequestURI(path);
        if (auth != null) req.addHeader("Authorization", auth);
        MockHttpServletResponse res = new MockHttpServletResponse();
        FilterChain chain = (r, s) -> {
            chained.incrementAndGet();
            if (seen != null) seen[0] = (MockHttpServletRequest) r;
        };
        filter.doFilter(req, res, chain);
        return res;
    }

    @Test
    void noKeyOrAJwtIsA401AndNeverReachesTheController() throws Exception {
        ApiKeyAuthFilter f = new ApiKeyAuthFilter(Optional.of(authenticator));
        AtomicInteger chained = new AtomicInteger();
        assertThat(call(f, "/api/v1/ext/bookings", null, chained, null).getStatus()).isEqualTo(401);
        assertThat(call(f, "/api/v1/ext/bookings", "Bearer eyJhbGciOiJIUzI1NiJ9.e30.sig", chained, null).getStatus()).isEqualTo(401);
        assertThat(call(f, "/api/v1/ext/bookings", "Bearer bqk_wrong", chained, null).getStatus()).isEqualTo(401);
        assertThat(call(f, "/api/v1/ext/bookings", "Basic abc", chained, null).getStatus()).isEqualTo(401);
        assertThat(chained.get()).isZero();
    }

    @Test
    void aValidKeyPutsItsOwnSalonOnTheRequest() throws Exception {
        ApiKeyAuthFilter f = new ApiKeyAuthFilter(Optional.of(authenticator));
        AtomicInteger chained = new AtomicInteger();
        MockHttpServletRequest[] seen = new MockHttpServletRequest[1];
        MockHttpServletResponse res = call(f, "/api/v1/ext/bookings", "Bearer " + GOOD, chained, seen);
        assertThat(res.getStatus()).isEqualTo(200);
        assertThat(chained.get()).isEqualTo(1);
        ApiKeyPrincipal p = (ApiKeyPrincipal) seen[0].getAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR);
        assertThat(p.businessId()).isEqualTo(42L);
        assertThat(p.has("read:bookings")).isTrue();
        assertThat(p.has("write:bookings")).isFalse();
    }

    @Test
    void theFilterDoesNothingOutsideTheOpenApi() throws Exception {
        ApiKeyAuthFilter f = new ApiKeyAuthFilter(Optional.of(authenticator));
        AtomicInteger chained = new AtomicInteger();
        MockHttpServletRequest[] seen = new MockHttpServletRequest[1];
        // A key on a hub route is just a bearer value: no principal, nothing granted.
        call(f, "/api/bookings", "Bearer " + GOOD, chained, seen);
        assertThat(chained.get()).isEqualTo(1);
        assertThat(seen[0].getAttribute(ApiKeyAuthFilter.PRINCIPAL_ATTR)).isNull();
        // "/api/v1/extra" is not under /api/v1/ext.
        assertThat(ApiKeyAuthFilter.applies("/api/v1/extra")).isFalse();
        assertThat(ApiKeyAuthFilter.applies("/api/v1/ext/clients")).isTrue();
    }

    @Test
    void eachKeyHasItsOwnRateLimit() throws Exception {
        ApiKeyAuthFilter f = new ApiKeyAuthFilter(Optional.of(authenticator));
        ReflectionTestUtils.setField(f, "perMinute", 3);
        AtomicInteger chained = new AtomicInteger();
        for (int i = 0; i < 3; i++) {
            assertThat(call(f, "/api/v1/ext/clients", "Bearer " + GOOD, chained, null).getStatus()).isEqualTo(200);
        }
        MockHttpServletResponse limited = call(f, "/api/v1/ext/clients", "Bearer " + GOOD, chained, null);
        assertThat(limited.getStatus()).isEqualTo(429);
        assertThat(limited.getHeader("Retry-After")).isNotNull();
        assertThat(chained.get()).isEqualTo(3);
    }

    /** Data feeds only (IMPORTDATA cannot send headers): ?api_key= is read there and nowhere else. */
    @Test
    void theApiKeyQueryParameterWorksOnFeedsOnly() throws Exception {
        ApiKeyAuthFilter f = new ApiKeyAuthFilter(Optional.of(authenticator));
        AtomicInteger chained = new AtomicInteger();
        MockHttpServletRequest feed = new MockHttpServletRequest("GET", "/api/v1/ext/feed/bookings.csv");
        feed.setRequestURI("/api/v1/ext/feed/bookings.csv");
        feed.setParameter("api_key", GOOD);
        MockHttpServletResponse ok = new MockHttpServletResponse();
        f.doFilter(feed, ok, (r, s2) -> chained.incrementAndGet());
        assertThat(ok.getStatus()).isEqualTo(200);
        assertThat(chained.get()).isEqualTo(1);

        MockHttpServletRequest other = new MockHttpServletRequest("GET", "/api/v1/ext/bookings");
        other.setRequestURI("/api/v1/ext/bookings");
        other.setParameter("api_key", GOOD);
        MockHttpServletResponse refused = new MockHttpServletResponse();
        f.doFilter(other, refused, (r, s2) -> chained.incrementAndGet());
        assertThat(refused.getStatus()).isEqualTo(401);

        MockHttpServletRequest wrong = new MockHttpServletRequest("GET", "/api/v1/ext/feed/clients.json");
        wrong.setRequestURI("/api/v1/ext/feed/clients.json");
        wrong.setParameter("api_key", "bqk_nope");
        MockHttpServletResponse bad = new MockHttpServletResponse();
        f.doFilter(wrong, bad, (r, s2) -> chained.incrementAndGet());
        assertThat(bad.getStatus()).isEqualTo(401);
        assertThat(chained.get()).isEqualTo(1);
    }
}
