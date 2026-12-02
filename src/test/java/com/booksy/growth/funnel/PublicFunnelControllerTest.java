package com.booksy.growth.funnel;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.booksy.platform.security.AppAudience;
import com.booksy.platform.security.PublicRoutes;

class PublicFunnelControllerTest {

    FunnelEventService service = mock(FunnelEventService.class);
    MockMvc mvc = MockMvcBuilders.standaloneSetup(new PublicFunnelController(service, true)).build();

    static final String OK = "{\"event\":\"app_open\",\"app\":\"ios_business\","
            + "\"anonId\":\"6f1c2b9a-8e4d-4f30-92ab-45cd00000001\",\"appVersion\":\"1.0.3\",\"platform\":\"ios\"}";

    @Test
    void validEventIs204AndIngestedWithTheForwardedIp() throws Exception {
        mvc.perform(post("/api/public/funnel/events").contentType(MediaType.APPLICATION_JSON).content(OK)
                .header("X-Forwarded-For", "5.6.7.8, 10.0.0.1")).andExpect(status().isNoContent());
        verify(service).ingest(any(), eq("5.6.7.8"));
    }

    @Test
    void sendBeaconTextBodyIsAccepted() throws Exception {
        mvc.perform(post("/api/public/funnel/events").contentType(MediaType.TEXT_PLAIN).content(OK))
                .andExpect(status().isNoContent());
        verify(service).ingest(any(), anyString());
    }

    @Test
    void garbageEmptyAndOversizedBodiesAreSilently204() throws Exception {
        mvc.perform(post("/api/public/funnel/events").contentType(MediaType.APPLICATION_JSON).content("{nope"))
                .andExpect(status().isNoContent());
        mvc.perform(post("/api/public/funnel/events").contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isNoContent());
        String big = OK.replace("\"platform\":\"ios\"", "\"platform\":\"ios\",\"pad\":\"" + "x".repeat(1100) + "\"");
        mvc.perform(post("/api/public/funnel/events").contentType(MediaType.APPLICATION_JSON).content(big))
                .andExpect(status().isNoContent());
        verify(service, never()).ingest(any(), any());
    }

    @Test
    void routeIsAnonymousAndOpenToEveryApp() {
        org.assertj.core.api.Assertions.assertThat(PublicRoutes.isPublic("POST", "/api/public/funnel/events")).isTrue();
        org.assertj.core.api.Assertions.assertThat(PublicRoutes.isPublic("GET", "/api/public/funnel/events")).isFalse();
        org.assertj.core.api.Assertions.assertThat(AppAudience.allowedFor("POST", "/api/public/funnel/events"))
                .containsExactlyInAnyOrder("web", "hub", "admin");
        org.assertj.core.api.Assertions.assertThat(AppAudience.allowedFor("GET", "/api/admin/funnel")).containsExactly("admin");
    }
}
