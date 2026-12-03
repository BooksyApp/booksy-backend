package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.api.Test;

class TeamPermissionsTest {

    private static final Set<String> STAFF = Set.of("TILL", "CLIENTS_VIEW", "CLIENTS_MANAGE");
    private static final Set<String> ALL = RolePresets.assignable();

    private static boolean allowed(Set<String> perms, String method, String path) {
        // PERMS-2026-12: written with the old coarse keys; a role holding them reads as their bundles.
        return TeamPermissions.denial(PermissionEquivalenceTest.migrated(perms), method, path) == null;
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
    void clientListExportNeedsItsOwnPermission() {
        assertThat(allowed(STAFF, "GET", "/api/clients/business/1/export")).isFalse();
        assertThat(allowed(Set.of("CLIENTS_VIEW", "MARKETING"), "GET", "/api/clients/business/1/export")).isFalse();
        assertThat(allowed(Set.of("CLIENTS_VIEW", "CLIENTS_EXPORT"), "GET", "/api/clients/business/1/export")).isFalse();
        assertThat(allowed(STAFF, "GET", "/api/clients/business/1")).isTrue();
    }

    @Test
    void ownerOnlyThingsAreClosedEvenWithEveryPermission() {
        // ROLES-2026-12: editing roles is now the ROLES_MANAGE permission (ALL has it).
        assertThat(allowed(ALL, "POST", "/api/businesses/1/roles")).isTrue();
        assertThat(allowed(Set.of("TEAM"), "POST", "/api/businesses/1/roles")).isFalse();
        assertThat(allowed(Set.of("TEAM"), "PUT", "/api/staff/4/role")).isFalse();
        assertThat(allowed(ALL, "DELETE", "/api/businesses/1")).isFalse();
        assertThat(allowed(ALL, "GET", "/api/businesses/1/promotion")).isFalse();
        // ...but the rest of the salon is open.
        assertThat(allowed(ALL, "PUT", "/api/businesses/1")).isTrue();
        assertThat(allowed(ALL, "GET", "/api/businesses/1/roles")).isTrue();
        assertThat(allowed(ALL, "POST", "/api/payments/refund/5")).isTrue();
    }

    @Test
    void staffPortfolioChangesNeedLooksPublish() {
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/staff/7/portfolio")).isTrue();
        assertThat(allowed(STAFF, "POST", "/api/businesses/1/staff/7/portfolio")).isFalse();
        assertThat(allowed(STAFF, "DELETE", "/api/businesses/1/staff/7/portfolio/0")).isFalse();
        assertThat(allowed(Set.of("LOOKS_PUBLISH"), "POST", "/api/businesses/1/staff/7/portfolio")).isTrue();
        assertThat(allowed(Set.of("LOOKS_PUBLISH"), "PUT", "/api/businesses/1/staff/0/portfolio/order")).isTrue();
        assertThat(allowed(Set.of("LOOKS_PUBLISH"), "DELETE", "/api/businesses/1/staff/0/portfolio/0")).isTrue();
    }

    @Test
    void anUnlistedChangeIsRefusedByDefault() {
        assertThat(allowed(ALL, "POST", "/api/some-new-endpoint/1")).isFalse();
        // PERMS-2026-12: reads are listed too now; an unlisted one is refused as well.
        assertThat(allowed(Set.of(), "GET", "/api/some-new-endpoint/1")).isFalse();
    }

    @Test
    void expensesProfitAndTimesheetCorrectionsAreNotForTheFloor() {
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/expenses")).isFalse();
        assertThat(allowed(STAFF, "POST", "/api/businesses/1/expenses")).isFalse();
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/profit-and-loss")).isFalse();
        assertThat(allowed(Set.of("MONEY"), "GET", "/api/businesses/1/profit-and-loss")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/payroll")).isFalse();
        // Clocking in/out and "who is in" stay open to the team; the full sheet and edits do not.
        assertThat(allowed(STAFF, "POST", "/api/businesses/1/timesheets/clock-in")).isTrue();
        assertThat(allowed(STAFF, "POST", "/api/businesses/1/timesheets/clock-out")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/timesheets/open")).isTrue();
        assertThat(allowed(STAFF, "GET", "/api/businesses/1/timesheets")).isFalse();
        assertThat(allowed(STAFF, "PUT", "/api/businesses/1/timesheets/9")).isFalse();
        assertThat(allowed(Set.of("TEAM"), "PUT", "/api/businesses/1/timesheets/9")).isTrue();
    }
}
