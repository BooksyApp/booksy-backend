package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Role isolation (2026-11-17): every salon-hub page must keep working with a hub token. The
 * calls below are what the panel's pages send (salon-hub/src, ids replaced by 1): calendar,
 * clients, till, team, hours, time-off, waitlist, catalog, campaigns, referral, reviews,
 * support, settings. A new route group that takes one of these away from "hub" fails here.
 */
class AppAudienceHubPagesTest {

    private static final List<String> HUB_CALLS = List.of(
            // calendar
            "GET /api/bookings/business/1", "GET /api/bookings/1", "POST /api/bookings", "PUT /api/bookings/1",
            "DELETE /api/bookings/1", "GET /api/waitlist/business/1", "DELETE /api/waitlist/business/1/1",
            "GET /api/time-off/business/1", "POST /api/time-off", "DELETE /api/time-off/1",
            "GET /api/shifts/business/1/date/1", "POST /api/shifts/business/1", "DELETE /api/shifts/1/business/1",
            // clients
            "GET /api/clients/business/1", "POST /api/clients/business/1", "GET /api/businesses/1/client-visits",
            // till / sales / gift cards / products
            "GET /api/sales/1", "POST /api/sales", "DELETE /api/sales/1", "GET /api/gift-cards/1", "POST /api/gift-cards",
            "GET /api/products/business/1", "POST /api/products/business/1", "DELETE /api/products/1/business/1",
            // team, catalog
            "GET /api/staff/business/1", "GET /api/staff/1/business/1", "POST /api/staff/1/invite",
            "DELETE /api/staff/1/business/1", "GET /api/services/business/1", "POST /api/services/business/1",
            "GET /api/services/1/combo-items", "DELETE /api/services/1/business/1",
            // hours, settings, salon
            "GET /api/business-hours/business/1", "PUT /api/business-hours/business/1",
            "GET /api/business-hours-exceptions/business/1", "POST /api/business-hours-exceptions",
            "GET /api/businesses/1", "PUT /api/businesses/1", "GET /api/businesses/1/settings",
            "PUT /api/businesses/1/settings", "POST /api/businesses", "GET /api/businesses/panel/x",
            // growth: campaigns, referral, reviews, support
            "GET /api/marketing/campaigns/business/1", "POST /api/marketing/campaigns/business/1",
            "GET /api/referrals/analytics/business/1", "POST /api/referrals/codes", "GET /api/referral/me",
            "GET /api/reviews/business/1", "GET /api/support/tickets", "POST /api/support/tickets",
            // FG-W5-07 / FG-W5-11: report builder, API keys, webhooks (hub-only)
            "POST /api/businesses/1/custom-reports/run", "GET /api/businesses/1/custom-reports",
            "GET /api/businesses/1/api-keys", "POST /api/businesses/1/api-keys",
            "GET /api/businesses/1/webhooks", "POST /api/businesses/1/webhooks/1/test",
            // session
            "GET /api/auth/me", "POST /api/auth/validate", "POST /api/auth/logout");

    @Test
    @DisplayName("every salon-hub page's API calls accept a hub token")
    void hubPagesAcceptHubToken() {
        for (String call : HUB_CALLS) {
            String[] mp = call.split(" ", 2);
            assertThat(AppAudience.allowedFor(mp[0], mp[1])).as(call).contains(AppAudience.HUB);
        }
    }

    @Test
    @DisplayName("the same salon calls refuse a customer (web) and a back-office (admin) token")
    void hubPagesRefuseOtherApps() {
        for (String call : HUB_CALLS) {
            String[] mp = call.split(" ", 2);
            String path = mp[1];
            boolean shared = path.startsWith("/api/auth") || path.startsWith("/api/support")
                    || path.startsWith("/api/referral/") || (mp[0].equals("GET") && path.startsWith("/api/reviews"))
                    || (mp[0].equals("GET") && path.startsWith("/api/business-hours/business"))
                    || (mp[0].equals("POST") && path.equals("/api/uploads"));
            if (shared) continue;
            assertThat(AppAudience.allowedFor(mp[0], path)).as(call).doesNotContain(AppAudience.WEB, AppAudience.ADMIN);
        }
    }

    @Test
    @DisplayName("a customer can upload a review photo; admin cannot")
    void customerCanUploadReviewPhoto() {
        assertThat(AppAudience.allowedFor("POST", "/api/uploads")).contains(AppAudience.WEB, AppAudience.HUB)
                .doesNotContain(AppAudience.ADMIN);
    }

    @Test
    @DisplayName("web push: a customer (web) and a staff member (hub) can subscribe; admin cannot")
    void pushSubscriptionRoutesAreWebAndHub() {
        for (String m : List.of("GET", "POST", "DELETE")) {
            assertThat(AppAudience.allowedFor(m, "/api/notifications/device-tokens")).contains(AppAudience.WEB, AppAudience.HUB)
                    .doesNotContain(AppAudience.ADMIN);
        }
        assertThat(AppAudience.allowedFor("GET", "/api/notifications/device-tokens/web-push-key"))
                .contains(AppAudience.WEB, AppAudience.HUB).doesNotContain(AppAudience.ADMIN);
        // A person's own notification list and switches are open to the customer and the salon panel.
        for (String p : List.of("/api/notifications/inbox", "/api/notifications/inbox/unread-count",
                "/api/notifications/inbox/read", "/api/notifications/inbox/12/read", "/api/notifications/preferences")) {
            assertThat(AppAudience.allowedFor("GET", p)).contains(AppAudience.WEB, AppAudience.HUB).doesNotContain(AppAudience.ADMIN);
        }
        // The rest of /api/notifications stays closed to customers.
        assertThat(AppAudience.allowedFor("GET", "/api/notifications/settings")).doesNotContain(AppAudience.WEB);
        assertThat(AppAudience.allowedFor("POST", "/api/notifications/booking-event")).containsExactly(AppAudience.ADMIN);
    }

    @Test
    @DisplayName("customer messaging accepts a web token only")
    void customerMessagingIsWebOnly() {
        assertThat(AppAudience.allowedFor("POST", "/api/messaging/conversations")).containsExactly(AppAudience.WEB);
        assertThat(AppAudience.allowedFor("GET", "/api/messaging")).containsExactly(AppAudience.WEB);
    }

    @Test
    @DisplayName("FG-W5-11: the open API accepts no sign-in token of any app (API keys only)")
    void openApiTakesNoSignInToken() {
        for (String m : List.of("GET", "POST")) {
            assertThat(AppAudience.allowedFor(m, "/api/v1/ext/bookings")).isEmpty();
            assertThat(AppAudience.allowedFor(m, "/api/v1/ext")).isEmpty();
        }
    }
}
