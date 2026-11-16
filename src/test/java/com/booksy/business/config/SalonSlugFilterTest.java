package com.booksy.business.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.servlet.FilterChain;
import jakarta.servlet.http.HttpServletRequest;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.booksy.business.api.SalonSlugs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

class SalonSlugFilterTest {

    private final SalonSlugs slugs = mock(SalonSlugs.class);
    private final PublicIds publicIds = mock(PublicIds.class);
    private final SalonSlugFilter filter = new SalonSlugFilter(slugs, publicIds);

    private String run(String uri, MockHttpServletResponse res) throws Exception {
        AtomicReference<String> seen = new AtomicReference<>();
        FilterChain chain = (req, r) -> seen.set(((HttpServletRequest) req).getRequestURI());
        filter.doFilter(new MockHttpServletRequest("GET", uri), res, chain);
        return seen.get();
    }

    @Test
    void uuidIsResolvedAsPublicIdNotSlug() throws Exception {
        UUID u = UUID.fromString("3f1c2a7e-9b4d-4c11-8e2f-5a6b7c8d9e01");
        when(publicIds.find(PublicIdKind.BUSINESS, u)).thenReturn(Optional.of(42L));
        assertThat(run("/api/public/studios/" + u + "/services", new MockHttpServletResponse()))
                .isEqualTo("/api/public/studios/42/services");
        verify(slugs, never()).resolve(any());
    }

    @Test
    void unknownUuidIs404() throws Exception {
        UUID u = UUID.randomUUID();
        when(publicIds.find(PublicIdKind.BUSINESS, u)).thenReturn(Optional.empty());
        MockHttpServletResponse res = new MockHttpServletResponse();
        assertThat(run("/api/public/salons/" + u, res)).isNull();
        assertThat(res.getStatus()).isEqualTo(404);
    }

    @Test
    void slugStillResolves() throws Exception {
        when(slugs.resolve("krakow-cuts_482913")).thenReturn(Optional.of(7L));
        assertThat(run("/api/public/studios/krakow-cuts_482913/business-hours", new MockHttpServletResponse()))
                .isEqualTo("/api/public/studios/7/business-hours");
    }

    @Test
    void numericPassesThroughUntouched() throws Exception {
        assertThat(run("/api/public/studios/42", new MockHttpServletResponse())).isEqualTo("/api/public/studios/42");
        verify(slugs, never()).resolve(any());
        verify(publicIds, never()).find(any(), any());
    }
}
