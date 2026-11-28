package com.booksy.business.config;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.business.api.SalonSlugs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * Regression (phase 2 report): /api/public/studios/{ref} must route a slug, a number and the
 * salon's public UUID (any case) to the same salon; an unknown UUID is a 404.
 */
class SalonSlugFilterRoutingTest {

    @RestController
    static class Echo {
        @GetMapping("/api/public/studios/{studioId}")
        public String studio(@PathVariable long studioId) {
            return "salon " + studioId;
        }

        @GetMapping("/api/public/studios/{studioId}/services")
        public String services(@PathVariable int studioId) {
            return "services " + studioId;
        }
    }

    @RestController
    static class Bad {
        @org.springframework.web.bind.annotation.PostMapping("/api/public/studios/{studioId}/basket/slots")
        public String slots(@PathVariable long studioId) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "bad body");
        }
    }

    private static final UUID U = UUID.fromString("f114b9b4-9658-4d07-98a8-7159987a1ade");

    private MockMvc mvc() {
        SalonSlugs slugs = mock(SalonSlugs.class);
        PublicIds ids = mock(PublicIds.class);
        when(slugs.resolve(any())).thenReturn(Optional.empty());
        when(slugs.resolve("xezer-spa-masaj_956502")).thenReturn(Optional.of(4L));
        when(ids.find(any(), any())).thenReturn(Optional.empty());
        when(ids.find(PublicIdKind.BUSINESS, U)).thenReturn(Optional.of(4L));
        return MockMvcBuilders.standaloneSetup(new Echo()).addFilters(new SalonSlugFilter(slugs, ids)).build();
    }

    @Test
    void slugNumberAndUuidReachTheSameSalon() throws Exception {
        MockMvc mvc = mvc();
        for (String ref : new String[] {"4", "xezer-spa-masaj_956502", U.toString(), U.toString().toUpperCase()}) {
            mvc.perform(get("/api/public/studios/" + ref)).andExpect(status().isOk()).andExpect(content().string("salon 4"));
            mvc.perform(get("/api/public/studios/" + ref + "/services"))
                    .andExpect(status().isOk()).andExpect(content().string("services 4"));
        }
    }

    @Test
    void unknownUuidIs404() throws Exception {
        mvc().perform(get("/api/public/studios/" + UUID.randomUUID())).andExpect(status().isNotFound());
    }

    @Test
    void errorInstanceKeepsThePublicPathNotTheNumericId() throws Exception {
        SalonSlugs slugs = mock(SalonSlugs.class);
        PublicIds ids = mock(PublicIds.class);
        when(ids.find(PublicIdKind.BUSINESS, U)).thenReturn(Optional.of(4L));
        MockMvc mvc = MockMvcBuilders.standaloneSetup(new Bad())
                .setControllerAdvice(new com.booksy.platform.web.GlobalExceptionHandler(),
                        new com.booksy.platform.web.OriginalPathProblemInstanceAdvice())
                .addFilters(new SalonSlugFilter(slugs, ids)).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/public/studios/" + U + "/basket/slots"))
                .andExpect(status().isBadRequest())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.instance")
                        .value("/api/public/studios/" + U + "/basket/slots"));
    }
}
