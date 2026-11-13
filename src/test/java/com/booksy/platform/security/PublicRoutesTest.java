package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** #111: /api/public/** is an explicit allow-list, not a blanket permitAll. */
class PublicRoutesTest {

    @Test
    void theKnownPublicRoutesAreReachableAnonymously() {
        assertThat(PublicRoutes.isPublic("POST", "/api/public/auth/register")).isTrue();
        assertThat(PublicRoutes.isPublic("POST", "/api/public/auth/register/customer")).isTrue();
        assertThat(PublicRoutes.isPublic("POST", "/api/public/auth/login")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services/7/staff-availability")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/salons/42/services")).isTrue();
    }

    @Test
    void anUnknownRouteUnderApiPublicIsNotPublic() {
        assertThat(PublicRoutes.isPublic("GET", "/api/public/secrets")).isFalse();
        assertThat(PublicRoutes.isPublic("POST", "/api/public/studios")).isFalse();      // writes stay closed
        assertThat(PublicRoutes.isPublic("DELETE", "/api/public/studios/42")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/auth/register")).isFalse(); // wrong method
        assertThat(PublicRoutes.isPublic("GET", "/api/public/bookings/business/1")).isFalse(); // #36
    }

    @Test
    void freeTimesNeedASignedInCustomer() {
        // Product decision 2026-11-13: web and app ask the customer to sign in before showing times.
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services/7/slots")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services/7/availability")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/krakow-cuts_482913/services/7/slots")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/salons/42/availability")).isFalse();
        // The salon itself, its menu and its opening hours stay public.
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/business-hours")).isTrue();
    }
}
