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

    /** WRITE is any non-read method (DELETE included); DELETE only a delete. */
    private enum On { READ, WRITE, DELETE, ANY }

    /** A rule needs every one of {@code needs} (none = open to the whole team). */
    private record Rule(On on, Pattern path, TeamPermission[] needs) {}

    private static Rule r(On on, String regex, @Nullable TeamPermission... needs) {
        return new Rule(on, Pattern.compile(regex), needs == null ? new TeamPermission[0] : needs);
    }

    /** Never for a team member, whatever their role. */
    private static final List<Rule> OWNER_ONLY = List.of(
            r(On.ANY, "^/api/businesses/\\d+/promotion(/.*)?$", (TeamPermission[]) null),
            r(On.ANY, ".*/(subscription|subscriptions|billing|stripe)(/.*)?$", (TeamPermission[]) null),
            r(On.WRITE, "^/api/businesses/\\d+/branches$", (TeamPermission[]) null),
            // FG-W5-09: the side-by-side report of all the owner's salons.
            r(On.ANY, "^/api/analytics/owner(/.*)?$", (TeamPermission[]) null),
            // FG-W5-08: the owner's switch for sharing clients across their salons.
            r(On.ANY, "^/api/clients/sharing$", (TeamPermission[]) null),
            // The owner's cross-salon client list, history and adopt: other salons' clients are not a team member's to browse.
            r(On.ANY, "^/api/clients/shared(/.*)?$", (TeamPermission[]) null),
            // FG-W5-11: API keys and webhooks give a program the salon's data; only the owner hands that out.
            r(On.ANY, "^/api/businesses/\\d+/(api-keys|webhooks)(/.*)?$", (TeamPermission[]) null),
            // Own domain and the integrations marketplace: the owner's settings.
            r(On.ANY, "^/api/businesses/\\d+/(custom-domain|integrations)(/.*)?$", (TeamPermission[]) null),
            // FG-W5-10: the central service and price list is the owner's.
            r(On.ANY, "^/api/catalog/central(/.*)?$", (TeamPermission[]) null));

    private static final List<Rule> RULES = List.of(
            // ROLES-2026-12: roles are a permission of their own (never the Owner role: BusinessRoleService).
            r(On.WRITE, "^/api/businesses/\\d+/roles(/.*)?$", TeamPermission.ROLES_MANAGE),
            r(On.WRITE, "^/api/staff/[^/]+/role$", TeamPermission.ROLES_MANAGE),
            r(On.READ, "^/api/businesses/\\d+/roles(/.*)?$", (TeamPermission[]) null),
            // Allowed to every team member: their own time off, their own sign-in bits.
            r(On.WRITE, "^/api/time-off$", (TeamPermission[]) null),
            // Bookings: own ones always; others' need BOOKINGS_ALL (checked by the filter).
            // FG-W2-09: the salon's quiet-hour and last-minute offers.
            r(On.WRITE, "^/api/bookings/business/\\d+/slot-discounts$", TeamPermission.BOOKINGS_ALL),
            // FG-W2-03: importing another calendar's future bookings.
            r(On.WRITE, "^/api/bookings/business/\\d+/import(/preview)?$", TeamPermission.BOOKINGS_ALL, TeamPermission.BOOKINGS_CREATE),
            // FG-W3-01: a package books several specialists at once, so it needs the whole-calendar permission.
            r(On.WRITE, "^/api/bookings/package$", TeamPermission.BOOKINGS_ALL, TeamPermission.BOOKINGS_CREATE),
            // ROLES-2026-12: a series or a multi-service visit spans other columns.
            r(On.WRITE, "^/api/bookings/visit/[^/]+/reschedule$", TeamPermission.BOOKINGS_ALL, TeamPermission.BOOKINGS_EDIT),
            r(On.WRITE, "^/api/bookings/series/[^/]+/cancel$", TeamPermission.BOOKINGS_ALL, TeamPermission.BOOKINGS_CANCEL),
            r(On.WRITE, "^/api/bookings/series-preview$", (TeamPermission[]) null),
            // Own appointments with the action's permission; others' also need BOOKINGS_ALL (the filter).
            r(On.WRITE, "^/api/bookings$", TeamPermission.BOOKINGS_CREATE),
            r(On.DELETE, "^/api/bookings/(\\d+|[0-9a-fA-F-]{36})$", TeamPermission.BOOKINGS_CANCEL),
            r(On.WRITE, "^/api/bookings/(\\d+|[0-9a-fA-F-]{36})/(cancel|no-show)$", TeamPermission.BOOKINGS_CANCEL),
            r(On.WRITE, "^/api/bookings/(\\d+|[0-9a-fA-F-]{36})(/(confirm|complete))?$", TeamPermission.BOOKINGS_EDIT),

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
            // ROLES-2026-12: ringing up a sale is the till; voiding one gives the money back.
            r(On.WRITE, "^/api/sales$", TeamPermission.TILL),
            r(On.WRITE, "^/api/sales/[^/]+$", TeamPermission.SALES_VOID),
            r(On.WRITE, "^/api/payments/checkout/[^/]+$", TeamPermission.TILL),
            // ROLES-2026-12: payouts, forfeited deposits, booqi wallet payouts and commission
            // payments to the team are the money view, reading included.
            r(On.ANY, "^/api/businesses/\\d+/(payouts|deposit-forfeits|wallet/payouts|wallet/revenue-split)(/.*)?$", TeamPermission.MONEY),
            r(On.ANY, "^/api/payments(/(business/.*|[^/]+/(status|cancel)))?$", TeamPermission.MONEY),
            r(On.ANY, "^/api/staff/business/\\d+/[^/]+/chair-rent(/.*)?$", TeamPermission.MONEY),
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
            r(On.WRITE, "^/api/businesses/\\d+/online-sales(/.*)?$", TeamPermission.ONLINE_BOOKING),
            r(On.ANY, "^/api/businesses/\\d+/shop/orders(/.*)?$", TeamPermission.TILL),
            r(On.WRITE, "^/api/businesses/\\d+/shop/products/[^/]+$", TeamPermission.CATALOG),
            r(On.WRITE, "^/api/clients/[^/]+/wallet/top-ups/[^/]+/refund$", TeamPermission.MONEY),
            r(On.ANY, "^/api/(commissions|commission-rules)(/.*)?$", TeamPermission.MONEY),
            r(On.ANY, "^/api/businesses/\\d+/payroll(/.*)?$", TeamPermission.PAYROLL),
            r(On.ANY, "^/api/businesses/\\d+/(money-settings|tips|invoices|tax-summary)(/.*)?$", TeamPermission.MONEY),
            // FG-W1-08: the salon's costs and profit are the owner's / bookkeeper's, not the floor's.
            r(On.ANY, "^/api/businesses/\\d+/(expenses|profit-and-loss)(/.*)?$", TeamPermission.MONEY),
            // FG-W1-07: anyone clocks in/out; the timesheet itself (all staff) and corrections are
            // for whoever manages the team.
            r(On.WRITE, "^/api/businesses/\\d+/timesheets/(clock-in|clock-out)$", (TeamPermission[]) null),
            r(On.READ, "^/api/businesses/\\d+/timesheets$", TeamPermission.TEAM),
            r(On.WRITE, "^/api/businesses/\\d+/timesheets/\\d+$", TeamPermission.TEAM),

            // R02 G3: the whole client list leaving booqi — owner, or a role that runs marketing (Manager).
            // ROLES-2026-12: its own permission now (the seeded Manager has it).
            r(On.READ, "^/api/clients/business/\\d+/export$", TeamPermission.CLIENTS_EXPORT),
            r(On.READ, "^/api/clients/[^/]+/export$", TeamPermission.CLIENTS_EXPORT),
            // ROLES-2026-12: client records reached through the salon's path need the same as /api/clients.
            r(On.READ, "^/api/businesses/\\d+/(client-visits|clients/filter|clients/[^/]+/(crm|fields|record|appointments))$", TeamPermission.CLIENTS_VIEW),
            r(On.READ, "^/api/businesses/\\d+/(loyalty-card/clients|loyalty-cards/[^/]+/holders|memberships/members)$", TeamPermission.CLIENTS_VIEW),
            r(On.READ, "^/api/loyalty/business/\\d+/client/.*$", TeamPermission.CLIENTS_VIEW),
            r(On.WRITE, "^/api/businesses/\\d+/clients/[^/]+/block$", TeamPermission.CLIENTS_BLOCK),
            r(On.WRITE, "^/api/businesses/\\d+/(clients/[^/]+/(notes|photos|tags|fields)|client-notes/[^/]+|client-photos/[^/]+|client-tags(/[^/]+)?|client-fields(/[^/]+)?)$", TeamPermission.CLIENTS_MANAGE),
            // FG-W4-04: the salon's inbox with its clients. Reading and replying both need CLIENTS_VIEW.
            r(On.ANY, "^/api/businesses/[^/]+/messages(/.*)?$", TeamPermission.CLIENTS_VIEW),
            r(On.READ, "^/api/clients(/.*)?$", TeamPermission.CLIENTS_VIEW),
            r(On.READ, "^/api/bookings/business/\\d+/clients$", TeamPermission.CLIENTS_VIEW),
            // FG-W1-01: tomorrow's WhatsApp reminders — whoever may work everyone's bookings.
            r(On.ANY, "^/api/businesses/\\d+/whatsapp-reminders(/.*)?$", TeamPermission.BOOKINGS_ALL),
            r(On.WRITE, "^/api/clients(/.*)?$", TeamPermission.CLIENTS_MANAGE),

            r(On.ANY, "^/api/(marketing|referrals|invitations)(/.*)?$", TeamPermission.MARKETING),
            // ROLES-2026-12: automations, the message log and SMS estimates, stories, loyalty tiers.
            r(On.ANY, "^/api/businesses/\\d+/(marketing-automation|messaging/.*)$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/businesses/\\d+/(stories(/.*)?|loyalty-tiers)$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/promo-codes(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/businesses/\\d+/(loyalty-cards|loyalty-settings|offers|review-requests)(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/loyalty(/.*)?$", TeamPermission.MARKETING),
            r(On.WRITE, "^/api/businesses/\\d+/reviews/[^/]+/report$", TeamPermission.REVIEWS_REPORT),
            r(On.WRITE, "^/api/businesses/\\d+/reviews(/.*)?$", TeamPermission.REVIEWS),

            r(On.WRITE, "^/api/(services|categories|addons|products|packages)(/.*)?$", TeamPermission.CATALOG),
            r(On.WRITE, "^/api/businesses/\\d+/memberships(/.*)?$", TeamPermission.CATALOG),
            // ROLES-2026-12: purchase prices and suppliers are not for the floor; stock changes need the catalogue.
            r(On.ANY, "^/api/businesses/\\d+/(purchase-orders|suppliers)(/.*)?$", TeamPermission.INVENTORY),
            r(On.WRITE, "^/api/businesses/\\d+/stock/.*$", TeamPermission.INVENTORY),
            r(On.WRITE, "^/api/businesses/\\d+/services/[^/]+/products$", TeamPermission.CATALOG),
            r(On.WRITE, "^/api/(quick-sale|resource-types)/business/\\d+(/.*)?$", TeamPermission.CATALOG),
            r(On.WRITE, "^/api/bookings/business/\\d+/services/[^/]+/peak-pricing$", TeamPermission.CATALOG),

            // FG-STAFF-ICS: own calendar link, or any team member's for a manager (checked by the filter).
            r(On.WRITE, "^/api/calendar/staff/[^/]+/token/regenerate$", (TeamPermission[]) null),
            // ROLES-2026-12: adding a member and sending the invitation.
            r(On.WRITE, "^/api/staff$", TeamPermission.TEAM_INVITE),
            r(On.WRITE, "^/api/staff/[^/]+/invite$", TeamPermission.TEAM_INVITE),
            r(On.WRITE, "^/api/(staff|shifts|time-off)(/.*)?$", TeamPermission.TEAM),
            // FG-W2-29: a specialist's portfolio is part of the team's profiles.
            r(On.WRITE, "^/api/businesses/\\d+/staff/\\d+/portfolio(/.*)?$", TeamPermission.LOOKS_PUBLISH),
            // Looks: the salon's public "works" feed, same permission as the portfolio.
            r(On.WRITE, "^/api/businesses/\\d+/looks(/.*)?$", TeamPermission.LOOKS_PUBLISH),
            // FG-W5-01: monthly targets per team member, set and read by owner and managers.
            r(On.ANY, "^/api/businesses/\\d+/staff-targets(/.*)?$", TeamPermission.TEAM),
            // ROLES-2026-12: the rota (shifts, blocks, copying a week).
            r(On.WRITE, "^/api/businesses/\\d+/rota(/.*)?$", TeamPermission.TEAM),

            r(On.READ, "^/api/businesses/\\d+/notification-settings$", TeamPermission.SETTINGS),
            // ROLES-2026-12: who did what in the salon, and the salon's own settings pages.
            r(On.READ, "^/api/businesses/\\d+/audit-log$", TeamPermission.SETTINGS),
            r(On.READ, "^/api/businesses/\\d+/reviews/reports$", TeamPermission.REVIEWS),
            r(On.WRITE, "^/api/businesses/\\d+/hub-events/read$", (TeamPermission[]) null),
            r(On.WRITE, "^/api/businesses/\\d+/(settings/notification-texts|google-review-link)$", TeamPermission.SETTINGS),
            r(On.WRITE, "^/api/businesses/\\d+/settings$", TeamPermission.ONLINE_BOOKING),
            r(On.WRITE, "^/api/staff-assignment/business/\\d+$", TeamPermission.SETTINGS),
            r(On.WRITE, "^/api/businesses/\\d+(/(notification-settings|loyalty-card(/.*)?|photos(/\\d+)?))?$", TeamPermission.SETTINGS),
            r(On.WRITE, "^/api/(business-hours|business-hours-exceptions)(/.*)?$", TeamPermission.HOURS),
            r(On.WRITE, "^/api/onboarding(/.*)?$", TeamPermission.SETTINGS));

    /** Why this request is refused for a team member with these permissions, or null when allowed. */
    @Nullable static String denial(Set<String> perms, String method, String path) {
        boolean read = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
        if ("DELETE".equalsIgnoreCase(method) && path.matches("^/api/businesses/\\d+$")) {
            return "Only the salon owner can do this";
        }
        for (Rule rule : OWNER_ONLY) {
            if (applies(rule, read, "DELETE".equalsIgnoreCase(method)) && rule.path().matcher(path).matches()) {
                return "Only the salon owner can do this";
            }
        }
        boolean delete = "DELETE".equalsIgnoreCase(method);
        for (Rule rule : RULES) {
            if (applies(rule, read, delete) && rule.path().matcher(path).matches()) {
                for (TeamPermission need : rule.needs()) {
                    if (!perms.contains(need.name())) return "Your role does not include \"" + need.label() + "\"";
                }
                return null;
            }
        }
        return read ? null : "Your role does not include this";
    }

    private static boolean applies(Rule rule, boolean read, boolean delete) {
        return switch (rule.on()) {
            case ANY -> true;
            case READ -> read;
            case WRITE -> !read;
            case DELETE -> delete;
        };
    }
}
