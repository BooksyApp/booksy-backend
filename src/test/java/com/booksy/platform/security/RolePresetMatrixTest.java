package com.booksy.platform.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/**
 * ROLES-2026-12: the preset roles seeded by V421 against the highest-risk endpoints.
 * 200 = the role rules let the request through, 403 = refused. Keep the sets in sync with
 * seed_business_roles in V421__default_roles_complete.sql.
 */
class RolePresetMatrixTest {

    static final Set<String> MANAGER = Arrays.stream(TeamPermission.values()).map(Enum::name)
            .filter(k -> !k.equals("ROLES_MANAGE")).collect(Collectors.toSet());
    static final Set<String> RECEPTIONIST = Set.of("CALENDAR_ALL", "BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL",
            "BOOKINGS_ALL", "BOOKING_OVERRIDE", "TILL", "SALES_DISCOUNT", "SALES_VIEW", "CLIENTS_VIEW", "CLIENTS_MANAGE", "REVIEWS");
    static final Set<String> SPECIALIST = Set.of("BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL", "TILL",
            "SALES_DISCOUNT", "CLIENTS_VIEW", "CLIENTS_MANAGE");
    static final Set<String> CASHIER = Set.of("CALENDAR_ALL", "TILL", "SALES_DISCOUNT", "SALES_VOID", "SALES_VIEW", "CLIENTS_VIEW");

    private static Set<String> role(String name) {
        return switch (name) {
            case "MANAGER" -> MANAGER;
            case "RECEPTIONIST" -> RECEPTIONIST;
            case "SPECIALIST" -> SPECIALIST;
            case "CASHIER" -> CASHIER;
            default -> throw new IllegalArgumentException(name);
        };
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
    })
    void presetRolesAgainstRiskyEndpoints(String role, String method, String path, int expected) {
        String denial = TeamPermissions.denial(role(role), method, path);
        assertThat(denial == null ? 200 : 403).as(denial == null ? "allowed" : denial).isEqualTo(expected);
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource({"BOOKINGS_CREATE", "SALES_VOID", "CLIENTS_EXPORT", "ROLES_MANAGE", "ONLINE_BOOKING"})
    void everyNewKeyHasAzAndRuText(String key) {
        TeamPermission p = TeamPermission.valueOf(key);
        assertThat(p.labelAz()).isNotBlank();
        assertThat(p.labelRu()).isNotBlank();
        assertThat(p.groupAz()).isNotBlank();
    }
}
