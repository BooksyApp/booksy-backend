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
    void whiteLabelHelpAndTrackingAreAnonymousGetsOnly() {
        assertThat(PublicRoutes.isPublic("GET", "/api/public/white-label/ask")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/white-label/resolve")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/help")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/integrations/salon_123456/tracking")).isTrue();
        assertThat(PublicRoutes.isPublic("POST", "/api/public/help")).isFalse();
        assertThat(PublicRoutes.isPublic("PUT", "/api/public/white-label/ask")).isFalse();
        // the owner's own settings are not public
        assertThat(PublicRoutes.isPublic("GET", "/api/businesses/5/custom-domain")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/businesses/5/integrations")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/admin/help")).isFalse();
    }

    @Test
    void theCampaignLinkIsAnAnonymousGetOnly() {
        assertThat(PublicRoutes.isPublic("GET", "/api/public/campaign-click/abc.def")).isTrue();
        assertThat(PublicRoutes.isPublic("POST", "/api/public/campaign-click/abc.def")).isFalse();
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
    void freeTimesArePublicAgain() {
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services/7/slots")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/studios/42/services/7/availability")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/salons/42/availability")).isTrue();
    }

    @Test
    void openApiPassesTheJwtCheckButNothingElseIsAffected() {
        // FG-W5-11: /api/v1/ext/** is authenticated by ApiKeyAuthFilter, not by a JWT.
        assertThat(PublicRoutes.isPublic("GET", "/api/v1/ext/bookings")).isTrue();
        assertThat(PublicRoutes.isPublic("POST", "/api/v1/ext/bookings")).isTrue();
        // Hub-only routes still demand a JWT, so an API key (not a JWT) is a 401 there.
        assertThat(PublicRoutes.isPublic("GET", "/api/bookings")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/businesses/1/api-keys")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/v1/extra")).isFalse();
        assertThat(PublicRoutes.isPublic("GET", "/api/v1")).isFalse();
    }
}
