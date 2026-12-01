package com.booksy.platform.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Founder rule 2026-12-02: what a salon owner may call before booqi approves the salon. */
class BusinessApprovalGateTest {

    @ParameterizedTest(name = "{0} {1} -> {2}")
    @CsvSource({
            // always reachable: sign-in, status, own salon record, support, sign-out, push registration
            "POST,   /api/auth/login,                           allowed",
            "GET,    /api/auth/me,                              allowed",
            "GET,    /api/auth/salon-approval,                  allowed",
            "POST,   /api/auth/logout,                          allowed",
            "DELETE, /api/auth/me,                              allowed",
            "GET,    /api/public/platform,                      allowed",
            "POST,   /api/support/tickets,                      allowed",
            "GET,    /api/support/tickets/ABC,                  allowed",
            "POST,   /api/notifications/device-tokens,          allowed",
            "GET,    /api/businesses,                           allowed",
            "GET,    /api/businesses/12,                        allowed",
            "GET,    /api/businesses/12/support,                allowed",
            // everything else is closed
            "PUT,    /api/businesses/12,                        blocked",
            "GET,    /api/businesses/12/settings,               blocked",
            "PUT,    /api/businesses/12/settings,               blocked",
            "GET,    /api/businesses/12/onboarding,             blocked",
            "POST,   /api/businesses,                           blocked",
            "GET,    /api/bookings/business/12,                 blocked",
            "POST,   /api/bookings,                             blocked",
            "POST,   /api/staff,                                blocked",
            "GET,    /api/services/business/12,                 blocked",
            "POST,   /api/sales,                                blocked",
            "GET,    /api/clients/business/12/export,           blocked",
            "GET,    /api/analytics/business/12/overview,       blocked",
            "PUT,    /api/business-hours/business/12,           blocked",
            "GET,    /api/notifications/inbox,                  blocked",
    })
    void pendingOwnerMatrix(String method, String path, String expected) {
        assertThat(BusinessApprovalGate.allowedWhileNotApproved(method, path) ? "allowed" : "blocked").isEqualTo(expected);
    }

    @Test
    void onlyPanelCallersAreGated() {
        assertThat(BusinessApprovalGate.hubCaller("hub", "BUSINESS_OWNER")).isTrue();
        assertThat(BusinessApprovalGate.hubCaller(null, "STAFF")).isTrue();
        assertThat(BusinessApprovalGate.hubCaller("web", "CUSTOMER")).isFalse();
        assertThat(BusinessApprovalGate.hubCaller("admin", "ADMIN")).isFalse();
        assertThat(BusinessApprovalGate.hubCaller(null, "CUSTOMER")).isFalse();
    }

    private static MockHttpServletRequest hub(String method, String uri) {
        MockHttpServletRequest req = new MockHttpServletRequest(method, uri);
        req.addHeader("X-User-Id", "7");
        req.addHeader("X-User-Role", "BUSINESS_OWNER");
        req.addHeader("X-User-App", "hub");
        return req;
    }

    @Test
    void pendingOwnerGets403ProblemWithAzDetail() throws Exception {
        SalonApprovalState state = mock(SalonApprovalState.class);
        when(state.forUser(7L)).thenReturn(new SalonApprovalState.UserStatus("PENDING", null));
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        new BusinessApprovalGate(state).doFilter(hub("GET", "/api/bookings/business/12"), res, chain);

        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentType()).startsWith("application/problem+json");
        assertThat(res.getContentAsString())
                .contains("\"code\":\"BUSINESS_PENDING_APPROVAL\"")
                .contains("Müraciətiniz yoxlanılır — tezliklə sizinlə əlaqə saxlayacağıq")
                .contains("\"approvalStatus\":\"PENDING\"");
        assertThat(chain.getRequest()).isNull();
    }

    @Test
    void rejectedOwnerGetsReason() throws Exception {
        SalonApprovalState state = mock(SalonApprovalState.class);
        when(state.forUser(7L)).thenReturn(new SalonApprovalState.UserStatus("REJECTED", "Ünvan yoxlanmadı"));
        MockHttpServletResponse res = new MockHttpServletResponse();
        new BusinessApprovalGate(state).doFilter(hub("POST", "/api/staff"), res, new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("\"code\":\"BUSINESS_REJECTED\"").contains("Ünvan yoxlanmadı");
    }

    @Test
    void approvedOwnerAndAllowedRoutesPass() throws Exception {
        SalonApprovalState state = mock(SalonApprovalState.class);
        when(state.forUser(7L)).thenReturn(new SalonApprovalState.UserStatus("APPROVED", null));
        MockFilterChain chain = new MockFilterChain();
        new BusinessApprovalGate(state).doFilter(hub("POST", "/api/staff"), new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();

        SalonApprovalState pending = mock(SalonApprovalState.class);
        when(pending.forUser(anyLong())).thenReturn(new SalonApprovalState.UserStatus("PENDING", null));
        MockFilterChain chain2 = new MockFilterChain();
        new BusinessApprovalGate(pending).doFilter(hub("GET", "/api/auth/salon-approval"), new MockHttpServletResponse(), chain2);
        assertThat(chain2.getRequest()).isNotNull();
    }

    @Test
    void customersNeverReachAnUnapprovedSalonPage() throws Exception {
        SalonApprovalState state = mock(SalonApprovalState.class);
        when(state.forBusiness(eq(55L), isNull())).thenReturn("PENDING");
        when(state.forBusiness(eq(56L), isNull())).thenReturn("APPROVED");
        MockHttpServletResponse res = new MockHttpServletResponse();
        new BusinessApprovalGate(state).doFilter(new MockHttpServletRequest("GET", "/api/public/studios/55/services"), res,
                new MockFilterChain());
        assertThat(res.getStatus()).isEqualTo(404);

        MockFilterChain chain = new MockFilterChain();
        new BusinessApprovalGate(state).doFilter(new MockHttpServletRequest("GET", "/api/public/salons/56"),
                new MockHttpServletResponse(), chain);
        assertThat(chain.getRequest()).isNotNull();

        when(state.forBusiness(isNull(), any())).thenReturn("REJECTED");
        MockHttpServletResponse res2 = new MockHttpServletResponse();
        new BusinessApprovalGate(state).doFilter(
                new MockHttpServletRequest("GET", "/api/public/studios/0b9d3c5e-8a51-4c64-9a8e-2f0f2a1c9b11/slots"), res2,
                new MockFilterChain());
        assertThat(res2.getStatus()).isEqualTo(404);
    }
}
