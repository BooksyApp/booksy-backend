package com.booksy.platform.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import jakarta.servlet.FilterChain;

import static org.assertj.core.api.Assertions.assertThat;

/** #73: every request carries a correlation id in the MDC and on the response. */
class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    @DisplayName("generates an id, exposes it in the MDC during the chain, echoes it, and clears it after")
    void generatesAndClears() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        MockHttpServletResponse res = new MockHttpServletResponse();
        String[] seenInChain = new String[1];
        FilterChain chain = (rq, rs) -> seenInChain[0] = MDC.get(RequestIdFilter.MDC_KEY);

        filter.doFilter(req, res, chain);

        assertThat(seenInChain[0]).isNotBlank();
        assertThat(res.getHeader(RequestIdFilter.HEADER)).isEqualTo(seenInChain[0]);
        assertThat(MDC.get(RequestIdFilter.MDC_KEY)).as("cleared after the request").isNull();
    }

    @Test
    @DisplayName("propagates a caller-supplied X-Request-Id")
    void propagatesInbound() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        req.addHeader(RequestIdFilter.HEADER, "abc-123");
        MockHttpServletResponse res = new MockHttpServletResponse();
        String[] seen = new String[1];

        filter.doFilter(req, res, (rq, rs) -> seen[0] = MDC.get(RequestIdFilter.MDC_KEY));

        assertThat(seen[0]).isEqualTo("abc-123");
        assertThat(res.getHeader(RequestIdFilter.HEADER)).isEqualTo("abc-123");
    }

    @Test
    @DisplayName("an over-long inbound id is replaced with a generated one")
    void rejectsAbsurdInbound() throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        req.addHeader(RequestIdFilter.HEADER, "x".repeat(200));
        MockHttpServletResponse res = new MockHttpServletResponse();
        String[] seen = new String[1];

        filter.doFilter(req, res, (rq, rs) -> seen[0] = MDC.get(RequestIdFilter.MDC_KEY));

        assertThat(seen[0]).hasSize(8);
    }
}
