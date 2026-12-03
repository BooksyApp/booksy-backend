package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Founder rule 2026-12-04: nobody inside a salon, owner included, may edit, delete, erase,
 * import or export client data; only a platform ADMIN can. No role can hold the six keys and
 * no preset seeds them.
 */
class ClientDataAdminOnlyTest {

    private static final List<String> SIX = List.of("client.edit", "client.delete", "client.erase", "client.import",
            "client.export", "client.fields", "business.audit_log");

    private static final String[][] ROUTES = {
            {"PUT", "/api/clients/5"},
            {"PATCH", "/api/clients/5"},
            {"DELETE", "/api/clients/5"},
            {"DELETE", "/api/clients/5/personal-data"},
            {"POST", "/api/clients/business/42/import"},
            {"POST", "/api/clients/business/42/import/preview"},
            {"GET", "/api/clients/business/42/export"},
            {"GET", "/api/clients/5/export"},
            {"PUT", "/api/businesses/42/clients/5/fields"},
    };

    private static final long OWNER = 100L;
    private JdbcTemplate jdbc;
    private TenantAuthorizationFilter filter;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        filter = new TenantAuthorizationFilter(jdbc);
        ReflectionTestUtils.setField(filter, "mappingsRaw", "/api/clients:clients,/api/businesses:@self");
        ReflectionTestUtils.setField(filter, "exemptRaw", "/api/customer");
        doReturn(42L).when(jdbc).query(contains("business_id FROM"), any(ResultSetExtractor.class), any());
        doReturn(OWNER).when(jdbc).query(contains("owner_id FROM businesses"), any(ResultSetExtractor.class), eq(42L));
    }

    private int run(String method, String pathAndQuery, String role, String app) throws Exception {
        String path = pathAndQuery.split("\\?")[0];
        MockHttpServletRequest req = new MockHttpServletRequest(method, path);
        req.setRequestURI(path);
        if (pathAndQuery.contains("?")) {
            for (String kv : pathAndQuery.split("\\?")[1].split("&")) req.setParameter(kv.split("=")[0], kv.split("=")[1]);
        }
        req.addHeader("X-User-Id", String.valueOf(OWNER));
        if (role != null) req.addHeader("X-User-Role", role);
        if (app != null) req.addHeader(EdgeAuthenticationFilter.USER_APP_HEADER, app);
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(req, res, chain);
        return chain.getRequest() != null ? 200 : res.getStatus();
    }

    @Test
    void theSalonOwnerGets403OnEveryClientEditDeleteEraseImportExportRoute() throws Exception {
        for (String[] r : ROUTES) {
            assertThat(run(r[0], r[1], "BUSINESS_OWNER", "hub")).as(r[0] + " " + r[1]).isEqualTo(403);
        }
    }

    @Test
    void salonWideActivityLogIsAdminOnlyButOneBookingsHistoryStaysReadable() throws Exception {
        String log = "/api/businesses/42/audit-log";
        assertThat(run("GET", log, "BUSINESS_OWNER", "hub")).isEqualTo(403);
        assertThat(run("GET", log + "?from=2026-01-01", "BUSINESS_OWNER", "hub")).isEqualTo(403);
        assertThat(run("GET", log, "ADMIN", "admin")).isEqualTo(200);
        // A booking's own history (?entityId=) is not the salon log: the booking permissions decide.
        assertThat(run("GET", log + "?entityId=5", "BUSINESS_OWNER", "hub")).isEqualTo(200);
        for (String system : List.of("MANAGER", "RECEPTIONIST", "SPECIALIST", "CASHIER")) {
            assertThat(TeamPermissions.adminOnlyDenial("GET", log)).as(system).isNotNull();
            assertThat(TeamPermissions.adminOnlyDenial("GET", log, true)).as(system).isNull();
            assertThat(TeamPermissions.denial(RolePresets.PRESETS.get(system), "GET", log)).as(system).isNull();
        }
    }

    @Test
    void platformAdminStillGetsThrough() throws Exception {
        for (String[] r : ROUTES) {
            assertThat(run(r[0], r[1], "ADMIN", "admin")).as(r[0] + " " + r[1]).isEqualTo(200);
        }
    }

    @Test
    void ownerKeepsTheRestOfClientWork() throws Exception {
        assertThat(run("GET", "/api/clients/business/42", "BUSINESS_OWNER", "hub")).isEqualTo(200);
        assertThat(run("POST", "/api/clients/business/42", "BUSINESS_OWNER", "hub")).isEqualTo(200);
    }

    @Test
    void everyDefaultRoleIsRefusedEvenIfItsStoredKeysStillHoldTheSix() {
        for (String system : List.of("MANAGER", "RECEPTIONIST", "SPECIALIST", "CASHIER")) {
            Set<String> perms = RolePresets.PRESETS.get(system);
            assertThat(perms).as(system).doesNotContainAnyElementsOf(SIX);
            for (String[] r : ROUTES) {
                assertThat(TeamPermissions.denial(perms, r[0], r[1])).as(system + " " + r[0] + " " + r[1]).isNotNull();
            }
        }
        // A role row written before V435 still holding the keys: loading drops them, and even
        // the raw keys do not open the routes.
        Set<String> stale = new java.util.HashSet<>(RolePresets.PRESETS.get("RECEPTIONIST"));
        stale.addAll(SIX);
        assertThat(LegacyPermissions.expand(stale)).doesNotContainAnyElementsOf(SIX);
        for (String[] r : ROUTES) {
            assertThat(TeamPermissions.adminOnlyDenial(r[0], r[1])).as(r[0] + " " + r[1]).isNotNull();
        }
    }

    @Test
    void noRoleBundleOrTemplateOffersTheSixAndTheCatalogMarksThemAdminOnly() {
        assertThat(RolePresets.assignable()).doesNotContainAnyElementsOf(SIX);
        assertThat(RolePresets.everything()).doesNotContainAnyElementsOf(SIX);
        for (String k : SIX) {
            TeamPermission p = TeamPermission.ofKey(k);
            assertThat(p).as(k).isNotNull();
            assertThat(p.adminOnly()).as(k).isTrue();
            assertThat(p.ownerOnly()).as(k).isFalse();
        }
        assertThat(LegacyPermissions.expand(Set.of("CLIENTS_MANAGE", "CLIENTS_EXPORT"))).doesNotContainAnyElementsOf(SIX);
    }
}
