package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

class TeamPermissionsTest {

    private static final Set<String> STAFF = Set.of("TILL", "CLIENTS_VIEW", "CLIENTS_MANAGE");
    private static final Set<String> ALL = Set.of(java.util.Arrays.stream(TeamPermission.values()).map(Enum::name).toArray(String[]::new));

    private static boolean allowed(Set<String> perms, String method, String path) {
        return TeamPermissions.denial(perms, method, path) == null;
    }

    @Test
    void staffTemplateCanWorkTheTillButNotSeeTheMoney() {
        assertThat(allowed(STAFF, "POST", "/api/payment-confirmation")).isTrue();
        assertThat(allowed(STAFF, "POST", "/api/businesses/1/cash-drawer/open")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/clients/business/1")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/services/business/1")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/analytics/business/1/overview")).isFalse();
        assertThat(allowed(STAFF, "GET", "/api/sales/business/1")).isFalse();
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/cash-drawer/history")).isFalse();
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/tips")).isFalse();
        assertThat(allowed(STAFF, "PUT", "/api/businesses/1")).isFalse();
        assertThat(allowed(STAFF, "POST", "/api/services/business/1")).isFalse();
        assertThat(allowed(STAFF, "POST", "/api/payments/refund/5")).isFalse();
    }

    @Test
    void clientListExportNeedsMarketingNotJustClientAccess() {
        assertThat(allowed(STAFF, "GET", "/api/clients/business/1/export")).isFalse();
        assertThat(allowed(Set.of("CLIENTS_VIEW", "MARKETING"), "GET", "/api/clients/business/1/export")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/clients/business/1")).isTrue();
    }

    @Test
    void ownerOnlyThingsAreClosedEvenWithEveryPermission() {
        assertThat(allowed(ALL, "POST", "/api/businesses/1/roles")).isFalse();
        assertThat(allowed(ALL, "DELETE", "/api/businesses/1/roles/3")).isFalse();
        assertThat(allowed(ALL, "PUT", "/api/staff/4/role")).isFalse();
        assertThat(allowed(ALL, "DELETE", "/api/businesses/1")).isFalse();
        assertThat(allowed(ALL, "GET", "/api/businesses/1/promotion")).isFalse();
        // ...but the rest of the salon is open.
        assertThat(allowed(ALL, "PUT", "/api/businesses/1")).isTrue();
        assertThat(allowed(ALL, "GET", "/api/businesses/1/roles")).isTrue();
        assertThat(allowed(ALL, "POST", "/api/payments/refund/5")).isTrue();
    }

    @Test
    void anUnlistedChangeIsRefusedByDefault() {
        assertThat(allowed(ALL, "POST", "/api/some-new-endpoint/1")).isFalse();
        assertThat(allowed(Set.of(), "GET", "/api/some-new-endpoint/1")).isTrue();
    }
}
