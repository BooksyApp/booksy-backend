package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.booksy.subscription.api.PlanAccessApi;

/** Which writes a plan gates, and that nothing a salon already has is ever gated. */
class PlanGateTest {

    /** A salon on {@code plan}: ranks start 0, pro 1, studio 2; feature minimums as seeded. */
    private static PlanAccessApi on(String plan, int maxStaff) {
        Map<String, String> min = Map.of("campaigns", "pro", "loyalty", "pro", "gift_cards", "pro",
                "deposits", "pro", "pos", "pro", "roles", "studio");
        Map<String, Integer> rank = Map.of("start", 0, "pro", 1, "studio", 2);
        return new PlanAccessApi() {
            public String effectivePlan(long id) { return plan; }
            public boolean hasFeature(long id, String f) {
                return !min.containsKey(f) || rank.get(plan) >= rank.get(min.get(f));
            }
            public String requiredPlan(String f) { return min.get(f); }
            public int maxStaff(long id) { return maxStaff; }
        };
    }

    private static PlanGate.Denial d(PlanAccessApi p, String method, String path, String body, int staff) {
        return PlanGate.denial(p, 7, method, path,
                body == null ? null : body.getBytes(StandardCharsets.UTF_8), () -> staff);
    }

    @Test
    void startIsRefusedProWritesWithTheRequiredPlan() {
        PlanAccessApi start = on("start", 1);
        for (String path : Set.of("/api/marketing/campaigns", "/api/promo-codes", "/api/businesses/7/offers",
                "/api/loyalty/redeem", "/api/businesses/7/loyalty-settings", "/api/gift-cards",
                "/api/businesses/7/cash-drawer/open")) {
            PlanGate.Denial denial = d(start, "POST", path, null, 0);
            assertThat(denial).as(path).isNotNull();
            assertThat(denial.requiredPlan()).as(path).isEqualTo("pro");
        }
    }

    @Test
    void proPassesProFeatures_butNotStudioOnes() {
        PlanAccessApi pro = on("pro", 3);
        assertThat(d(pro, "POST", "/api/marketing/campaigns", null, 0)).isNull();
        assertThat(d(pro, "POST", "/api/gift-cards", null, 0)).isNull();
        PlanGate.Denial roles = d(pro, "PUT", "/api/businesses/7/roles/3", null, 0);
        assertThat(roles).isNotNull();
        assertThat(roles.requiredPlan()).isEqualTo("studio");
        assertThat(d(on("studio", 10), "PUT", "/api/businesses/7/roles/3", null, 0)).isNull();
    }

    @Test
    void readsAreNeverGated() {
        PlanAccessApi start = on("start", 1);
        for (String path : Set.of("/api/marketing/campaigns", "/api/gift-cards", "/api/loyalty/accounts",
                "/api/businesses/7/roles", "/api/analytics/overview", "/api/sales/business/7")) {
            assertThat(d(start, "GET", path, null, 5)).as(path).isNull();
        }
    }

    @Test
    void coreWritesStayOpenOnStart() {
        PlanAccessApi start = on("start", 1);
        for (String path : Set.of("/api/bookings", "/api/clients", "/api/services", "/api/sales",
                "/api/payment-confirmation", "/api/business-hours")) {
            assertThat(d(start, "POST", path, null, 0)).as(path).isNull();
        }
    }

    @Test
    void depositsAreGatedOnlyWhenSwitchedOn() {
        PlanAccessApi start = on("start", 1);
        assertThat(d(start, "PUT", "/api/businesses/7", "{\"depositPercent\": 30}", 0)).isNotNull();
        assertThat(d(start, "PUT", "/api/businesses/7/settings", "{\"depositPercent\": 20}", 0)).isNotNull();
        assertThat(d(start, "PUT", "/api/businesses/7", "{\"depositPercent\": 0, \"name\": \"A\"}", 0)).isNull();
        assertThat(d(start, "PUT", "/api/businesses/7", "{\"name\": \"A\"}", 0)).isNull();
        assertThat(d(on("pro", 3), "PUT", "/api/businesses/7", "{\"depositPercent\": 30}", 0)).isNull();
    }

    @Test
    void staffCapBlocksAddingNotExisting() {
        PlanAccessApi start = on("start", 1);
        assertThat(d(start, "POST", "/api/staff", "{\"businessId\":7}", 0)).isNull();       // first one
        PlanGate.Denial denial = d(start, "POST", "/api/staff/business/7", null, 1);        // second
        assertThat(denial).isNotNull();
        assertThat(denial.feature()).isEqualTo("max_staff");
        assertThat(d(start, "PUT", "/api/staff/5", null, 1)).isNull();                      // editing
        assertThat(d(on("pro", 3), "POST", "/api/staff", null, 2)).isNull();
        assertThat(d(on("pro", 3), "POST", "/api/staff", null, 3)).isNotNull();
        // A launch-day salon keeps its higher cap.
        assertThat(d(on("pro", 10), "POST", "/api/staff", null, 5)).isNull();
    }
}
