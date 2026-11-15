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

    private int runWith(String method, String path, Long userId, String businessIdParam, String jsonBody) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setRequestURI(path);
        req.addHeader("X-User-Id", userId.toString());
        if (businessIdParam != null) req.setParameter("businessId", businessIdParam);
        if (jsonBody != null) {
            req.setContentType("application/json");
            req.setContent(jsonBody.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        return chain.getRequest() != null ? 200 : res.getStatus();
    }

    @Test
    @DisplayName("SEC-01: ?businessId=<own salon> cannot vouch for another salon's resource")
    void queryBusinessIdDoesNotOverrideResourceOwner() throws Exception {
        // staff 7 belongs to business 99, which OWNER does not own; OWNER owns 42.
        doReturn(99L).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), any());
        assertThat(runWith("GET", "/api/staff/7", OWNER, "42", null)).isEqualTo(403);
        assertThat(runWith("PUT", "/api/staff/7", OWNER, "42", "{\"name\":\"x\"}")).isEqualTo(403);
        // own resource with own businessId still passes
        doReturn(BUSINESS).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), any());
        assertThat(runWith("PUT", "/api/staff/7", OWNER, "42", null)).isEqualTo(200);
    }

    @Test
    @DisplayName("SEC-01: a body businessId of another salon is refused even when the path names the caller's own")
    void bodyBusinessIdIsCheckedToo() throws Exception {
        assertThat(runWith("POST", "/api/staff/business/42", OWNER, null,
                "{\"businessId\":99,\"name\":\"x\",\"email\":\"a@b.c\"}")).isEqualTo(403);
        assertThat(runWith("POST", "/api/staff/business/42", OWNER, null,
                "{\"businessId\":42,\"name\":\"x\"}")).isEqualTo(200);
        assertThat(runWith("POST", "/api/staff/business/42", OWNER, null, "{\"name\":\"x\"}")).isEqualTo(200);
    }

    @Test
    @DisplayName("SEC-02/03/04: campaign recipients, commission payments, staff calendar token, client packages are tenant-scoped")
    void newlyMappedRoutes() throws Exception {
        ReflectionTestUtils.setField(filter, "mappingsRaw", MAPPINGS
                + ",/api/marketing/campaigns:marketing_campaigns,/api/payments:commission_payments"
                + ",/api/calendar/staff:staff,/api/packages/client:clients");
        assertThat(run("GET", "/api/marketing/campaigns/5/recipients", OTHER_USER)).isEqualTo(403);
        assertThat(run("GET", "/api/marketing/campaigns/5/recipients", OWNER)).isEqualTo(200);
        assertThat(run("PUT", "/api/payments/5/cancel", OTHER_USER)).isEqualTo(403);
        assertThat(run("PUT", "/api/payments/5/status", OTHER_USER)).isEqualTo(403);
        assertThat(run("GET", "/api/calendar/staff/5/token", OTHER_USER)).isEqualTo(403);
        assertThat(run("GET", "/api/packages/client/5", OTHER_USER)).isEqualTo(403);
        assertThat(run("GET", "/api/packages/client/5", OWNER)).isEqualTo(200);
    }

    @Test
    @DisplayName("SEC-16: a team member without CALENDAR_ALL gets only their own calendar-feed token")
    void teamMemberCalendarTokenIsOwnOnly() throws Exception {
        ReflectionTestUtils.setField(filter, "mappingsRaw", MAPPINGS + ",/api/calendar/staff:staff");
        long teamUser = 300L;
        doReturn(new TenantAuthorizationFilter.Access(TenantAuthorizationFilter.Level.TEAM, 7L, java.util.Set.of()))
                .when(jdbc).query(contains("FROM staff s"), any(ResultSetExtractor.class), eq(BUSINESS), eq(teamUser));
        assertThat(run("GET", "/api/calendar/staff/7/token", teamUser)).isEqualTo(200);
        assertThat(run("GET", "/api/calendar/staff/8/token", teamUser)).isEqualTo(403);
    }
}
