package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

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
 * MULTI-ROLE: a salon-panel token no longer proves anything about a salon (any non-admin account can hold one), so
 * what the tenant filter reads (owner row, active staff row) is the whole gate.
 */
class MultiRoleTenantAccessTest {

    private static final String MAPPINGS =
            "/api/bookings/staff:staff,/api/staff:staff,/api/services:services,/api/businesses:@self,"
            + "/api/bookings:appointments,/api/clients:clients,/api/sales:sales";

    private static final long OWNER_OF_42 = 100L;
    private static final long NOBODY = 999L;   // an account with a hub token and no salon at all
    private static final long SALON_A = 42L;
    private static final long SALON_B = 43L;
    private static final long SALON_C = 44L;

    private JdbcTemplate jdbc;
    private TenantAuthorizationFilter filter;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        filter = new TenantAuthorizationFilter(jdbc);
        ReflectionTestUtils.setField(filter, "mappingsRaw", MAPPINGS);
        ReflectionTestUtils.setField(filter, "exemptRaw", "/api/customer");
        doReturn(SALON_A).when(jdbc).query(contains("business_id FROM"), any(ResultSetExtractor.class), any());
        doReturn(OWNER_OF_42).when(jdbc).query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(SALON_A));
    }

    private int run(String method, String path, long userId, String businessIdParam, String json) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setRequestURI(path);
        req.addHeader("X-User-Id", Long.toString(userId));
        req.addHeader("X-User-App", "hub");
        if (businessIdParam != null) req.setParameter("businessId", businessIdParam);
        if (json != null) {
            req.setContentType("application/json");
            req.setContent(json.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        return chain.getRequest() != null ? 200 : res.getStatus();
    }

    private static TenantAuthorizationFilter.Access team(long staffId, String... perms) {
        return new TenantAuthorizationFilter.Access(TenantAuthorizationFilter.Level.TEAM, staffId, Set.of(perms));
    }

    /** Regression 4: staff in A and B reads A and B, not C; the own-column limit is per salon. */
    @Test
    @DisplayName("MULTI-ROLE 4: a team member of two salons reaches both with their own permissions, never a third")
    void staffInTwoSalons() throws Exception {
        long user = 300L;
        doReturn(team(7L, TeamPermission.CALENDAR_VIEW_OWN.key())).when(jdbc)
                .query(contains("FROM staff s"), any(ResultSetExtractor.class), eq(SALON_A), eq(user));
        doReturn(team(9L, TeamPermission.CALENDAR_VIEW_OWN.key(), TeamPermission.CALENDAR_VIEW_ALL.key())).when(jdbc)
                .query(contains("FROM staff s"), any(ResultSetExtractor.class), eq(SALON_B), eq(user));
        doReturn(SALON_B).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), eq(9L));
        doReturn(SALON_B).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), eq(10L));
        doReturn(SALON_A).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), eq(7L));
        doReturn(SALON_A).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), eq(8L));
        doReturn(SALON_C).when(jdbc).query(contains("business_id FROM staff"), any(ResultSetExtractor.class), eq(20L));

        // Salon A: own column only.
        assertThat(run("GET", "/api/bookings/staff/7", user, null, null)).isEqualTo(200);
        assertThat(run("GET", "/api/bookings/staff/8", user, null, null)).isEqualTo(403);
        // Salon B: this role may see every column.
        assertThat(run("GET", "/api/bookings/staff/9", user, null, null)).isEqualTo(200);
        assertThat(run("GET", "/api/bookings/staff/10", user, null, null)).isEqualTo(200);
        // Salon C: not a member.
        assertThat(run("GET", "/api/bookings/staff/20", user, null, null)).isEqualTo(403);
    }

    /** Regression 5 (gate half): once the staff row is inactive the lookup finds nothing and every route of that salon is 403. */
    @Test
    @DisplayName("MULTI-ROLE 5: a deactivated team member has no access (no staff row = NONE)")
    void deactivatedStaffHasNoAccess() throws Exception {
        long user = 301L;
        // is_active = TRUE is part of the lookup; a deactivated row returns no result set row -> null -> NO_ACCESS
        doReturn(null).when(jdbc).query(contains("FROM staff s"), any(ResultSetExtractor.class), eq(SALON_A), eq(user));
        assertThat(run("GET", "/api/bookings/staff/7", user, null, null)).isEqualTo(403);
        assertThat(run("PUT", "/api/services/5", user, null, "{\"name\":\"x\"}")).isEqualTo(403);
    }

    /**
     * The invariant that makes "any account may hold a salon-panel token" safe: with no owned salon and no staff
     * row, EVERY hub-callable route that names a salon (path, ?businessId=, a resource id, a body businessId) is 403.
     * Routes with no tenant at all are the reviewed self-scoped ones (TenantRouteCoverageTest.SELF_SCOPED): they are
     * keyed by the caller's own identity and cannot reach a salon's data.
     */
    @Test
    @DisplayName("MULTI-ROLE: a hub token with no salon gets 403 on every salon-scoped hub route")
    void noSalonHubTokenIsRefusedOnEverySalonRoute() throws Exception {
        List<String> leaked = new ArrayList<>();
        int checked = 0;
        for (HubRoutes.Route r : HubRoutes.all()) {
            boolean write = !r.method().equals("GET") && !r.method().equals("DELETE");
            int status = run(r.method(), r.path(), NOBODY, "42", write ? "{\"businessId\":42}" : null);
            checked++;
            if (status != 403 && !SELF_SCOPED_PREFIXES.stream().anyMatch(r.path()::startsWith)) {
                leaked.add(r.key() + " -> " + status + " (" + r.handler() + ")");
            }
        }
        assertThat(checked).as("hub routes found").isGreaterThan(150);
        assertThat(new TreeSet<>(leaked))
                .as("hub routes a salon-less account got through; each must either name a salon the filter checks or be "
                        + "listed as self-scoped with a reason")
                .isEmpty();
    }

    /** Hub-callable routes keyed only by the caller's own identity (reviewed in TenantRouteCoverageTest). */
    private static final List<String> SELF_SCOPED_PREFIXES = List.of(
            "/api/notifications/", "/api/uploads", "/api/support/", "/api/referral/", "/api/messaging/",
            "/api/team-permissions", "/api/subscriptions/plans", "/api/invitations/", "/api/businesses/owner/",
            "/api/referrals/codes/", "/api/analytics/owner/", "/api/clients/sharing", "/api/businesses/panel/",
            "/api/reviews");
}
