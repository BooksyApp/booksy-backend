package com.booksy.platform.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.booksy.platform.security.EdgeAuthenticationFilter;

/**
 * #26: the API-tier limiter must key on the VERIFIED subject, which means running
 * after EdgeAuthenticationFilter (which wraps the request and hides the client's
 * own X-User-Id).
 */
class RateLimitFilterTest {

    private RateLimitFilter filter;

    @BeforeEach
    void setUp() {
        RateLimitProperties props = new RateLimitProperties();
        props.setApi(new RateLimitProperties.Bucket(1, 3));   // burst 3 for the API tier
        props.setAuth(new RateLimitProperties.Bucket(1, 2));  // burst 2 for the AUTH tier
        filter = new RateLimitFilter(props);
    }

    private int hit(String userId, String ip) throws Exception {
        return hit(userId, ip, "/api/services/1");
    }

    private int hit(String userId, String ip, String path) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setRemoteAddr(ip);
        if (userId != null) req.addHeader(EdgeAuthenticationFilter.USER_ID_HEADER, userId);
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res.getStatus();
    }

    @Test
    @DisplayName("#84: /api/public/auth/register uses the strict AUTH bucket, not PUBLIC")
    void publicAuthPathUsesAuthTier() throws Exception {
        assertThat(hit(null, "203.0.113.9", "/api/public/auth/register")).isEqualTo(200);
        assertThat(hit(null, "203.0.113.9", "/api/public/auth/register")).isEqualTo(200);
        assertThat(hit(null, "203.0.113.9", "/api/public/auth/register")).isEqualTo(429); // AUTH burst = 2
    }

    @Test
    @DisplayName("runs after EdgeAuthenticationFilter so it reads the verified identity")
    void orderedAfterEdgeAuth() {
        int rateLimitOrder = AnnotationUtils.findAnnotation(RateLimitFilter.class, Order.class).value();
        int edgeAuthOrder = AnnotationUtils.findAnnotation(EdgeAuthenticationFilter.class, Order.class).value();
        assertThat(rateLimitOrder).isGreaterThan(edgeAuthOrder);
    }

    @Test
    @DisplayName("each verified user gets an independent bucket")
    void perUserBuckets() throws Exception {
        assertThat(hit("7", "203.0.113.1")).isEqualTo(200);
        assertThat(hit("7", "203.0.113.1")).isEqualTo(200);
        assertThat(hit("7", "203.0.113.1")).isEqualTo(200);
        assertThat(hit("7", "203.0.113.1")).isEqualTo(429);   // user 7 burst exhausted

        assertThat(hit("8", "203.0.113.1")).isEqualTo(200);   // user 8 unaffected — separate key
    }

    @Test
    @DisplayName("no identity → falls back to an IP bucket")
    void ipFallback() throws Exception {
        assertThat(hit(null, "203.0.113.2")).isEqualTo(200);
        assertThat(hit(null, "203.0.113.2")).isEqualTo(200);
        assertThat(hit(null, "203.0.113.2")).isEqualTo(200);
        assertThat(hit(null, "203.0.113.2")).isEqualTo(429);
        assertThat(hit(null, "203.0.113.3")).isEqualTo(200);   // different IP, fresh bucket
    }

    @Test
    void theSitesOwnServerOnThePrivateNetworkGetsALargerBucket() throws Exception {
        RateLimitProperties props = new RateLimitProperties();
        props.setPublic(new RateLimitProperties.Bucket(1, 3)); // burst 3 for the PUBLIC tier
        filter = new RateLimitFilter(props);
        // Public tier burst in this test config is small; an outside IP runs out quickly...
        int outsideOk = 0;
        for (int i = 0; i < 20; i++) if (hit(null, "203.0.113.50", "/api/public/studios") == 200) outsideOk++;
        // ...while the web container (private address, no X-Forwarded-For) keeps going.
        int internalOk = 0;
        for (int i = 0; i < 20; i++) if (hit(null, "172.18.0.5", "/api/public/studios") == 200) internalOk++;
        assertThat(internalOk).isGreaterThan(outsideOk);
        // Sign-in stays strict even from inside.
        assertThat(RateLimitFilter.isInternal("172.18.0.5")).isTrue();
        assertThat(RateLimitFilter.isInternal("203.0.113.50")).isFalse();
        assertThat(RateLimitFilter.isInternal("example.com")).isFalse();
    }
}
