package com.booksy.platform.security;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.lang.Nullable;

/**
 * Which permission a request to a salon needs, for a signed-in team member who is not
 * the owner. The first matching rule decides. Reading anything no rule names is allowed
 * (a calendar needs the services, hours and team list); changing anything no rule names
 * is refused, so a new endpoint is closed to team members until it is listed here.
 */
final class TeamPermissions {

    private TeamPermissions() {}

    private enum On { READ, WRITE, ANY }

    private record Rule(On on, Pattern path, @Nullable TeamPermission needs) {}

    private static Rule r(On on, String regex, @Nullable TeamPermission needs) {
        return new Rule(on, Pattern.compile(regex), needs);
    }

    /** Never for a team member, whatever their role. */
    private static final List<Rule> OWNER_ONLY = List.of(
            r(On.WRITE, "^/api/businesses/\\d+/roles(/.*)?$", null),
            r(On.WRITE, "^/api/staff/\\d+/role$", null),
            r(On.ANY, "^/api/businesses/\\d+/promotion(/.*)?$", null),
            r(On.ANY, ".*/(subscription|subscriptions|billing|stripe)(/.*)?$", null),
            r(On.WRITE, "^/api/businesses/\\d+/branches$", null),
            // FG-W5-09: the side-by-side report of all the owner's salons.
            r(On.ANY, "^/api/analytics/owner(/.*)?$", null),
            // FG-W5-08: the owner's switch for sharing clients across their salons.
            r(On.ANY, "^/api/clients/sharing$", null),
            // The owner's cross-salon client list, history and adopt: other salons' clients are not a team member's to browse.
            r(On.ANY, "^/api/clients/shared(/.*)?$", null),
            // FG-W5-11: API keys and webhooks give a program the salon's data; only the owner hands that out.
            r(On.ANY, "^/api/businesses/\\d+/(api-keys|webhooks)(/.*)?$", null),
            // Own domain and the integrations marketplace: the owner's settings.
            r(On.ANY, "^/api/businesses/\\d+/(custom-domain|integrations)(/.*)?$", null),
            // FG-W5-10: the central service and price list is the owner's.
            r(On.ANY, "^/api/catalog/central(/.*)?$", null));

    private static final List<Rule> RULES = List.of(
            // Allowed to every team member: their own time off, their own sign-in bits.
            r(On.WRITE, "^/api/time-off$", null),
            // Bookings: own ones always; others' need BOOKINGS_ALL (checked by the filter).
            // FG-W2-09: the salon's quiet-hour and last-minute offers.
            r(On.WRITE, "^/api/bookings/business/\\d+/slot-discounts$", TeamPermission.BOOKINGS_ALL),
            // FG-W2-03: importing another calendar's future bookings.
            r(On.WRITE, "^/api/bookings/business/\\d+/import(/preview)?$", TeamPermission.BOOKINGS_ALL),
            // FG-W3-01: a package books several specialists at once, so it needs the whole-calendar permission.
            r(On.WRITE, "^/api/bookings/package$", TeamPermission.BOOKINGS_ALL),
            r(On.WRITE, "^/api/bookings(/(\\d+|[0-9a-fA-F-]{36})(/(cancel|confirm|no-show))?)?$", null),

            r(On.ANY, "^/api/analytics(/.*)?$", TeamPermission.ANALYTICS),
            // FG-W5-07: the custom report builder (a manager with the reports permission, or the owner).
            r(On.ANY, "^/api/businesses/\\d+/custom-reports(/.*)?$", TeamPermission.ANALYTICS),
            // FG-W5-06: the monthly revenue plan sits in the analytics revenue report.
            r(On.ANY, "^/api/businesses/\\d+/revenue-plan(/.*)?$", TeamPermission.ANALYTICS),
            r(On.ANY, "^/api/sales/business/\\d+/invoices$", TeamPermission.MONEY),
            // HUB-V3: the payments ledger is the money view (refunds, debts, online payments).
            r(On.ANY, "^/api/sales/business/\\d+/ledger$", TeamPermission.MONEY),
            r(On.READ, "^/api/sales(/.*)?$", TeamPermission.SALES_VIEW),
            r(On.WRITE, "^/api/payments/refund(/.*)?$", TeamPermission.REFUNDS),
            // FG-W6-08: a till refund. The service still requires the owner or a manager role.
            r(On.WRITE, "^/api/sales/[^/]+/refunds$", TeamPermission.REFUNDS),
            // FG-W4-02: the salon's consent forms are set up by whoever runs its settings.
            r(On.WRITE, "^/api/consent-forms(/.*)?$", TeamPermission.SETTINGS),
            r(On.ANY, "^/api/payment-confirmation$", TeamPermission.TILL),
            // The till's priced bill (CheckoutQuoteService): read-only, but it shows wallet and debt.
            r(On.ANY, "^/api/businesses/\\d+/checkout/quote$", TeamPermission.TILL),
            // FG-W6-04: a payment link / QR for a booking is made at the till.
            r(On.WRITE, "^/api/payments/link/[^/]+$", TeamPermission.TILL),
            r(On.ANY, "^/api/businesses/\\d+/cash-drawer/history$", TeamPermission.MONEY),
            r(On.ANY, "^/api/businesses/\\d+/cash-drawer(/.*)?$", TeamPermission.TILL),
            r(On.WRITE, "^/api/gift-cards(/.*)?$", TeamPermission.TILL),
            // FG-W6-05/06/09: online sales switches are settings; shop orders are handled at the till;
            // a wallet top-up refund moves money, so it needs the money permission.
            r(On.WRITE, "^/api/businesses/\\d+/online-sales(/.*)?$", TeamPermission.SETTINGS),
            r(On.ANY, "^/api/businesses/\\d+/shop/orders(/.*)?$", TeamPermission.TILL),
            r(On.WRITE, "^/api/businesses/\\d+/shop/products/[^/]+$", TeamPermission.CATALOG),
            r(On.WRITE, "^/api/clients/[^/]+/wallet/top-ups/[^/]+/refund$", TeamPermission.MONEY),
            r(On.ANY, "^/api/(commissions|commission-rules)(/.*)?$", TeamPermission.MONEY),
            r(On.ANY, "^/api/businesses/\\d+/(money-settings|tips|payroll|invoices|tax-summary)(/.*)?$", TeamPermission.MONEY),
            // FG-W1-08: the salon's costs and profit are the owner's / bookkeeper's, not the floor's.
            r(On.ANY, "^/api/businesses/\\d+/(expenses|profit-and-loss)(/.*)?$", TeamPermission.MONEY),
            // FG-W1-07: anyone clocks in/out; the timesheet itself (all staff) and corrections are
            // for whoever manages the team.
            r(On.WRITE, "^/api/businesses/\\d+/timesheets/(clock-in|clock-out)$", null),
            r(On.READ, "^/api/businesses/\\d+/timesheets$", TeamPermission.TEAM),
            r(On.WRITE, "^/api/businesses/\\d+/timesheets/\\d+$", TeamPermission.TEAM),

            // R02 G3: the whole client list leaving booqi — owner, or a role that runs marketing (Manager).
            r(On.READ, "^/api/clients/business/\\d+/export$", TeamPermission.MARKETING),
            // FG-W4-04: the salon's inbox with its clients. Reading and replying both need CLIENTS_VIEW.
            r(On.ANY, "^/api/businesses/[^/]+/messages(/.*)?$", TeamPermission.CLIENTS_VIEW),
            r(On.READ, "^/api/clients(/.*)?$", TeamPermission.CLIENTS_VIEW),
            r(On.READ, "^/api/bookings/business/\\d+/clients$", TeamPermission.CLIENTS_VIEW),
            // FG-W1-01: tomorrow's WhatsApp reminders — whoever may work everyone's bookings.
            r(On.ANY, "^/api/businesses/\\d+/whatsapp-reminders(/.*)?$", TeamPermission.BOOKINGS_ALL),
            r(On.WRITE, "^/api/clients(/.*)?$", TeamPermission.CLIENTS_MANAGE),

            r(On.ANY, "^/api/(marketing|referrals|invitations)(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/promo-codes(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/businesses/\\d+/(loyalty-cards|loyalty-settings|offers|review-requests)(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/loyalty(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/businesses/\\d+/reviews(/.*)?$", TeamPermission.REVIEWS),

            r(On.WRITE, "^/api/(services|categories|addons|products|packages)(/.*)?$", TeamPermission.CATALOG),
            r(On.WRITE, "^/api/businesses/\\d+/memberships(/.*)?$", TeamPermission.CATALOG),

            // FG-STAFF-ICS: own calendar link, or any team member's for a manager (checked by the filter).
            r(On.WRITE, "^/api/calendar/staff/[^/]+/token/regenerate$", null),
            r(On.WRITE, "^/api/(staff|shifts|time-off)(/.*)?$", TeamPermission.TEAM),
            // FG-W2-29: a specialist's portfolio is part of the team's profiles.
            r(On.WRITE, "^/api/businesses/\\d+/staff/\\d+/portfolio(/.*)?$", TeamPermission.TEAM),
            // Looks: the salon's public "works" feed, same permission as the portfolio.
            r(On.WRITE, "^/api/businesses/\\d+/looks(/.*)?$", TeamPermission.TEAM),
            r(On.READ, "^/api/businesses/\\d+/roles(/.*)?$", TeamPermission.TEAM),
            // FG-W5-01: monthly targets per team member, set and read by owner and managers.
            r(On.ANY, "^/api/businesses/\\d+/staff-targets(/.*)?$", TeamPermission.TEAM),

            r(On.READ, "^/api/businesses/\\d+/notification-settings$", TeamPermission.SETTINGS),
            r(On.WRITE, "^/api/businesses/\\d+(/(notification-settings|loyalty-card(/.*)?|photos(/\\d+)?))?$", TeamPermission.SETTINGS),
            r(On.WRITE, "^/api/(business-hours|business-hours-exceptions|onboarding)(/.*)?$", TeamPermission.SETTINGS));

    /** Why this request is refused for a team member with these permissions, or null when allowed. */
    @Nullable static String denial(Set<String> perms, String method, String path) {
        boolean read = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
        if ("DELETE".equalsIgnoreCase(method) && path.matches("^/api/businesses/\\d+$")) {
            return "Only the salon owner can do this";
        }
        for (Rule rule : OWNER_ONLY) {
            if (applies(rule, read) && rule.path().matcher(path).matches()) return "Only the salon owner can do this";
        }
        for (Rule rule : RULES) {
            if (applies(rule, read) && rule.path().matcher(path).matches()) {
                if (rule.needs() == null || perms.contains(rule.needs().name())) return null;
                return "Your role does not include \"" + rule.needs().label() + "\"";
            }
        }
        return read ? null : "Your role does not include this";
    }

    private static boolean applies(Rule rule, boolean read) {
        return rule.on() == On.ANY || (rule.on() == On.READ) == read;
    }
}
