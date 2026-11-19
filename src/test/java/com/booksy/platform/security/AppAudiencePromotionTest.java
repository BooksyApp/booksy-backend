package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** ADS-01: who may call the promotion measurement routes. */
class AppAudiencePromotionTest {

    @Test
    void publicEventsAreTheWebsAndNobodyElses() {
        assertThat(AppAudience.allowedFor("POST", "/api/public/promotions/events")).containsExactly("web");
    }

    @Test
    void theSalonsReportIsTheHubsAndTheBackOfficeListIsTheAdmins() {
        assertThat(AppAudience.allowedFor("GET", "/api/businesses/1/promotion/history")).containsExactly("hub");
        assertThat(AppAudience.allowedFor("GET", "/api/businesses/1/promotion/2/daily")).containsExactly("hub");
        assertThat(AppAudience.allowedFor("GET", "/api/admin/promotions")).containsExactly("admin");
    }

    @Test
    void theEventsRouteIsPublicSoAnonymousVisitorsCanReport() {
        assertThat(PublicRoutes.isPublic("POST", "/api/public/promotions/events")).isTrue();
        assertThat(PublicRoutes.isPublic("GET", "/api/public/promotions/events")).isFalse();
    }
}
