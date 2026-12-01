package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Set;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * ROLES-2026-12 / PERMS-2026-12: the preset roles (granular keys, RolePresets, seeded by V422)
 * against the highest-risk endpoints. 200 = the role rules let the request through, 403 = refused.
 */
class RolePresetMatrixTest {

    private static Set<String> role(String name) {
        return RolePresets.PRESETS.get(name);
    }

    @ParameterizedTest(name = "{0} {1} {2} -> {3}")
    @CsvSource({
            // finance, payouts, payroll
            "MANAGER,      GET,    /api/businesses/1/payouts,                 200",
            "RECEPTIONIST, GET,    /api/businesses/1/payouts,                 403",
            "SPECIALIST,   GET,    /api/businesses/1/payroll,                 403",
            "CASHIER,      GET,    /api/businesses/1/payroll,                 403",
            "MANAGER,      POST,   /api/businesses/1/payroll,                 200",
            "SPECIALIST,   GET,    /api/businesses/1/deposit-forfeits,        403",
            "CASHIER,      GET,    /api/payments/business/1,                  403",
            "SPECIALIST,   GET,    /api/staff/business/1/5/chair-rent,       403",
            // reports
            "MANAGER,      GET,    /api/analytics/business/1/overview,        200",
            "RECEPTIONIST, GET,    /api/analytics/business/1/overview,        403",
            "CASHIER,      GET,    /api/businesses/1/custom-reports,          403",
            // clients: export, block, records
            "MANAGER,      GET,    /api/clients/business/1/export,            200",
            "RECEPTIONIST, GET,    /api/clients/business/1/export,            403",
            "MANAGER,      PUT,    /api/businesses/1/clients/9/block,         200",
            "RECEPTIONIST, PUT,    /api/businesses/1/clients/9/block,         403",
            "SPECIALIST,   POST,   /api/businesses/1/clients/9/notes,         200",
            "CASHIER,      POST,   /api/businesses/1/clients/9/notes,         403",
            // settings, team, roles, billing, API keys
            "MANAGER,      PUT,    /api/businesses/1/settings,                200",
            "RECEPTIONIST, PUT,    /api/businesses/1/settings,                403",
            "MANAGER,      PUT,    /api/business-hours/business/1,            200",
            "SPECIALIST,   PUT,    /api/business-hours/business/1,            403",
            "MANAGER,      POST,   /api/staff,                                200",
            "RECEPTIONIST, POST,   /api/staff,                                403",
            "MANAGER,      POST,   /api/businesses/1/roles,                   403",
            "MANAGER,      PUT,    /api/staff/4/role,                         403",
            "MANAGER,      GET,    /api/businesses/1/billing,                 403",
            "MANAGER,      GET,    /api/businesses/1/api-keys,                403",
            "MANAGER,      GET,    /api/businesses/1/audit-log,               200",
            "SPECIALIST,   GET,    /api/businesses/1/audit-log,               403",
            // sales: create, void, refund
            "SPECIALIST,   POST,   /api/sales,                                200",
            "SPECIALIST,   DELETE, /api/sales/77,                             403",
            "CASHIER,      DELETE, /api/sales/77,                             200",
            "CASHIER,      POST,   /api/sales/77/refunds,                     403",
            "MANAGER,      POST,   /api/sales/77/refunds,                     200",
            // calendar actions
            "SPECIALIST,   PUT,    /api/bookings/12/complete,                 200",
            "CASHIER,      PUT,    /api/bookings/12/cancel,                   403",
            "CASHIER,      POST,   /api/bookings,                             403",
            "SPECIALIST,   POST,   /api/bookings/package,                     403",
            "RECEPTIONIST, POST,   /api/bookings/package,                     200",
            // inventory, looks
            "SPECIALIST,   GET,    /api/businesses/1/suppliers,               403",
            "MANAGER,      POST,   /api/businesses/1/stock/adjust,            200",
            "SPECIALIST,   POST,   /api/businesses/1/looks,                   403",
            "MANAGER,      POST,   /api/businesses/1/looks,                   200",
            // PERMS-2026-12: granular actions
            "SPECIALIST,   PUT,    /api/bookings/12/no-show,                  200",
            "CASHIER,      PUT,    /api/bookings/12/no-show,                  403",
            "SPECIALIST,   DELETE, /api/clients/9,                            200",
            "CASHIER,      GET,    /api/businesses/1/cash-drawer,             200",
            "CASHIER,      GET,    /api/businesses/1/cash-drawer/history,     403",
            "RECEPTIONIST, POST,   /api/waitlist/business/1,                  200",
            "SPECIALIST,   POST,   /api/waitlist/business/1,                  403",
            "SPECIALIST,   GET,    /api/waitlist/business/1,                  200",
            "RECEPTIONIST, PUT,    /api/businesses/1/reviews/3/reply,         200",
            "RECEPTIONIST, POST,   /api/businesses/1/reviews/3/report,        403",
            "MANAGER,      POST,   /api/businesses/1/payroll/4/approve,       200",
            "CASHIER,      GET,    /api/analytics/business/1/revenue,         403",
            "MANAGER,      GET,    /api/businesses/1/subscription,            403",
            "MANAGER,      DELETE, /api/businesses/1,                         403",
            "RECEPTIONIST, POST,   /api/clients/business/1/import,            200",
            "CASHIER,      POST,   /api/clients/business/1,                   403",
            "SPECIALIST,   POST,   /api/marketing/campaigns/business/1/5/queue, 403",
            "MANAGER,      POST,   /api/marketing/campaigns/business/1/5/queue, 200",
            "SPECIALIST,   GET,    /api/some-new-endpoint/1,                  403",
    })
    void presetRolesAgainstRiskyEndpoints(String role, String method, String path, int expected) {
        TeamPermissions.Denial denial = TeamPermissions.denial(role(role), method, path);
        assertThat(denial == null ? 200 : 403).as(denial == null ? "allowed" : denial.toString()).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void managerHasEverythingButRolesAndOwnerThings() {
        Set<String> expected = new java.util.TreeSet<>(RolePresets.assignable());
        expected.remove("role.edit");
        expected.remove("role.assign");
        assertThat(new java.util.TreeSet<>(role("MANAGER"))).isEqualTo(expected);
    }

    @org.junit.jupiter.api.Test
    void specialistSeesOnlyTheirOwnCalendar() {
        assertThat(role("SPECIALIST")).contains("calendar.view_own").doesNotContain("calendar.view_all",
                "booking.manage_all", "client.export", "report.revenue");
        assertThat(role("CASHIER")).contains("sale.create", "sale.void", "calendar.view_all").doesNotContain("sale.refund");
    }

    @org.junit.jupiter.api.Test
    void everyPresetIsAtLeastItsOldAccess() {
        RolePresets.LEGACY.forEach((k, old) -> assertThat(role(k)).containsAll(LegacyPermissions.expand(old)));
    }
}
