package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Pins the tenant-ownership enforcement for the bare-id routes the audit flagged as
 * cross-tenant IDOR (#50–#55). Those routes carry no {@code /business/{id}} segment, so
 * enforcement relies entirely on the {@code tenant.mappings} config resolving the target
 * businessId from a resource-id lookup. This test is the regression guard for that config.
 */
class TenantAuthorizationFilterTest {

    // The production mapping string (application.yml).
    private static final String MAPPINGS =
            "/api/commissions/appointment:appointments,/api/notifications/booking:appointments," +
            "/api/payments/checkout:appointments,/api/services/category:categories," +
            "/api/commission-rules:commission_rules,/api/business-hours:business_hours," +
            "/api/bookings/staff:staff,/api/time-off/staff:staff,/api/shifts/staff:staff," +
            "/api/appointments:appointments,/api/commissions:commissions,/api/invitations:invitations," +
            "/api/businesses:@self,/api/categories:categories,/api/services:services," +
            "/api/bookings:appointments,/api/time-off:time_off,/api/clients:clients," +
            "/api/addons:addons,/api/shifts:shifts,/api/staff:staff,/api/sales:sales";

    private static final long OWNER = 100L;
    private static final long OTHER_USER = 200L;
    private static final long BUSINESS = 42L; // every stubbed resource belongs to business 42

    private JdbcTemplate jdbc;
    private TenantAuthorizationFilter filter;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        filter = new TenantAuthorizationFilter(jdbc);
        ReflectionTestUtils.setField(filter, "mappingsRaw", MAPPINGS);
        ReflectionTestUtils.setField(filter, "exemptRaw", "/api/customer");

        // Any "SELECT business_id FROM <table> WHERE id = ?" → business 42.
        doReturn(BUSINESS).when(jdbc).query(contains("business_id FROM"), any(ResultSetExtractor.class), any());
        // "SELECT owner_id FROM businesses WHERE id = ?" → OWNER owns business 42, nobody else.
        doReturn(OWNER).when(jdbc).query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(BUSINESS));
    }

    private int run(String method, String path, Long userId) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setRequestURI(path);
        if (userId != null) req.addHeader("X-User-Id", userId.toString());
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        boolean passed = chain.getRequest() != null;
        return passed ? 200 : res.getStatus();
    }

    @Test
    @DisplayName("#113: the owner_id lookup is cached — a repeat request does not re-hit the DB")
    void ownershipLookupIsCached() throws Exception {
        assertThat(run("PUT", "/api/services/5", OWNER)).isEqualTo(200);
        assertThat(run("PUT", "/api/services/5", OWNER)).isEqualTo(200);
        assertThat(run("DELETE", "/api/services/5", OWNER)).isEqualTo(200);

        org.mockito.Mockito.verify(jdbc, org.mockito.Mockito.times(1))
                .query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(BUSINESS));
    }

    @Test
    @DisplayName("#50/#51 PUT/DELETE /api/services/{id}: owner passes, non-owner 403")
    void servicesBareId() throws Exception {
        assertThat(run("PUT", "/api/services/5", OWNER)).isEqualTo(200);
        assertThat(run("DELETE", "/api/services/5", OTHER_USER)).isEqualTo(403);
    }

    @Test
    @DisplayName("#53 POST /api/services/{id}/staff/{id}: non-owner 403")
    void assignStaff() throws Exception {
        assertThat(run("POST", "/api/services/5/staff/7", OWNER)).isEqualTo(200);
        assertThat(run("DELETE", "/api/services/5/staff/7", OTHER_USER)).isEqualTo(403);
    }

    @Test
    @DisplayName("#52 /api/addons/{id}/... : non-owner 403 (via /business/{id} in path)")
    void addons() throws Exception {
        // /business/42 in the path → resolved directly, owner check applies.
        assertThat(run("PUT", "/api/addons/5/business/42", OWNER)).isEqualTo(200);
        assertThat(run("PUT", "/api/addons/5/business/42", OTHER_USER)).isEqualTo(403);
    }

    @Test
    @DisplayName("#54 PUT /api/commission-rules/{id}, /api/commissions/{id}/cancel: non-owner 403")
    void commissions() throws Exception {
        assertThat(run("PUT", "/api/commission-rules/5", OTHER_USER)).isEqualTo(403);
        assertThat(run("PUT", "/api/commissions/5/cancel", OTHER_USER)).isEqualTo(403);
        assertThat(run("DELETE", "/api/commission-rules/5", OWNER)).isEqualTo(200);
    }

    @Test
    @DisplayName("#55 POST /api/payments/checkout/{bookingId}: non-owner 403")
    void paymentCheckout() throws Exception {
        assertThat(run("POST", "/api/payments/checkout/5", OWNER)).isEqualTo(200);
        assertThat(run("POST", "/api/payments/checkout/5", OTHER_USER)).isEqualTo(403);
    }

    @Test
    @DisplayName("a request with no identity header is not gated here (edge auth already 401'd it)")
    void noIdentityPasses() throws Exception {
        assertThat(run("PUT", "/api/services/5", null)).isEqualTo(200);
    }

    @Test
    @DisplayName("plan gating: a Start salon is answered 403 PLAN_REQUIRED on a Pro write; reads and core writes pass")
    void planGate() throws Exception {
        org.springframework.test.util.ReflectionTestUtils.invokeMethod(filter, "setPlans",
                new com.booksy.subscription.api.PlanAccessApi() {
                    public String effectivePlan(long id) { return "start"; }
                    public boolean hasFeature(long id, String f) { return false; }
                    public String requiredPlan(String f) { return "pro"; }
                    public int maxStaff(long id) { return 1; }
                });

        MockHttpServletRequest gated = new MockHttpServletRequest("POST", "/api/businesses/42/cash-drawer/open");
        gated.setRequestURI("/api/businesses/42/cash-drawer/open");
        gated.addHeader("X-User-Id", String.valueOf(OWNER));
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(gated, res, chain);
        assertThat(chain.getRequest()).isNull();
        assertThat(res.getStatus()).isEqualTo(403);
        assertThat(res.getContentAsString()).contains("PLAN_REQUIRED").contains("\"requiredPlan\":\"pro\"");

        assertThat(run("GET", "/api/businesses/42/cash-drawer", OWNER)).isEqualTo(200);   // read
        assertThat(run("PUT", "/api/services/5", OWNER)).isEqualTo(200);                  // core write
    }
}
