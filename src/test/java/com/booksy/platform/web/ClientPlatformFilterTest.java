package com.booksy.platform.web;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.FilterChain;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.booksy.platform.api.ClientPlatform;

class ClientPlatformFilterTest {

    private final ClientPlatformFilter filter = new ClientPlatformFilter();

    private Object[] run(String header) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", "/api/x");
        if (header != null) {
            req.addHeader(ClientPlatformFilter.HEADER, header);
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        String[] mdc = new String[1];
        FilterChain chain = (rq, rs) -> mdc[0] = MDC.get(ClientPlatformFilter.MDC_KEY);
        filter.doFilter(req, res, chain);
        assertThat(MDC.get(ClientPlatformFilter.MDC_KEY)).as("cleared").isNull();
        assertThat(res.getHeader(ClientPlatformFilter.HEADER)).as("nothing echoed").isNull();
        assertThat(res.getStatus()).isEqualTo(200);
        return new Object[]{req.getAttribute(com.booksy.platform.api.ClientPlatforms.REQUEST_ATTRIBUTE), mdc[0]};
    }

    @Test
    void present() throws Exception {
        Object[] r = run("WEB_BOO");
        assertThat(r[0]).isEqualTo(ClientPlatform.WEB_BOO);
        assertThat(r[1]).isEqualTo("WEB_BOO");
    }

    @Test
    void absent() throws Exception {
        assertThat(run(null)[0]).isEqualTo(ClientPlatform.UNKNOWN);
    }

    @Test
    void garbage() throws Exception {
        assertThat(run("x".repeat(500) + "\u0007")[0]).isEqualTo(ClientPlatform.UNKNOWN);
    }

    @Test
    void lowerCase() throws Exception {
        assertThat(run("ios_boo")[0]).isEqualTo(ClientPlatform.IOS_BOO);
    }
}
