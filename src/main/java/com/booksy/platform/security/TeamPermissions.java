package com.booksy.platform.security;

import static com.booksy.platform.security.TeamPermission.*;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import org.springframework.lang.Nullable;

/**
 * Which permission a request to a salon needs, for a signed-in team member who is not the
 * owner (PERMS-2026-12). The first matching rule decides. Every salon route is listed —
 * reads too — and anything no rule names is refused, so a new endpoint is closed to team
 * members until it is mapped here (TeamPermissionCoverageTest fails the build until then).
 *
 * <p>A rule needs all of its keys ({@link Need#ALL}), any one of them ({@link Need#ANY}),
 * nothing beyond being on the team ({@link Need#MEMBER}), or the owner ({@link Need#OWNER}).
 * Column limits (own calendar, own appointments, own time off, discounts) are checked after
 * this by {@link TenantAuthorizationFilter} with the keys in {@link #FILTER_CHECKED}.
 */
public final class TeamPermissions {

    private TeamPermissions() {}

    /** READ = GET/HEAD; WRITE = any other method; POST, PUT (PUT or PATCH) and DELETE single ones out. */
    enum On { READ, WRITE, POST, PUT, DELETE, ANY }

    enum Need { ALL, ANY, MEMBER, OWNER, ADMIN }

    /** One line of the table. */
    record Rule(On on, Pattern path, Need need, TeamPermission[] keys) {}

    /** Why a request is refused: the missing key (null when no key would help) and a message. */
    public record Denial(@Nullable String missingPermission, String message) {}

    /** Keys checked by the filter itself (the column limits), not by a rule. */
    static final Set<TeamPermission> FILTER_CHECKED = EnumSet.of(
            CALENDAR_VIEW_ALL, BOOKING_MANAGE_ALL, BOOKING_CONFLICT_OVERRIDE, SALE_DISCOUNT, CALENDAR_SYNC_ALL,
            TIMEOFF_MANAGE, BUSINESS_AUDIT_LOG);

    private static Rule all(On on, String regex, TeamPermission... keys) {
        return new Rule(on, Pattern.compile(regex), Need.ALL, keys);
    }

    private static Rule any(On on, String regex, TeamPermission... keys) {
        return new Rule(on, Pattern.compile(regex), Need.ANY, keys);
    }

    private static Rule member(On on, String regex) {
        return new Rule(on, Pattern.compile(regex), Need.MEMBER, new TeamPermission[0]);
    }

    private static Rule owner(On on, String regex, TeamPermission key) {
        return new Rule(on, Pattern.compile(regex), Need.OWNER, new TeamPermission[] {key});
    }

    /** Platform ADMIN only: refused to every salon user, the owner included. */
    private static Rule admin(On on, String regex, TeamPermission key) {
        return new Rule(on, Pattern.compile(regex), Need.ADMIN, new TeamPermission[] {key});
    }

    private static final String B = "^/api/businesses/\\d+";
    private static final String ID = "(\\d+|[0-9a-fA-F-]{36})";

    static final List<Rule> RULES = List.of(
            // ---- Owner only, whatever the role.
            owner(On.DELETE, "^/api/businesses/\\d+$", OWNER_DELETE_SALON),
            owner(On.ANY, B + "/promotion(/.*)?$", OWNER_PROMOTION),
            owner(On.ANY, ".*/(subscription|subscriptions|billing|stripe)(/.*)?$", OWNER_BILLING),
            owner(On.WRITE, B + "/branches$", OWNER_BRANCHES),
            owner(On.ANY, "^/api/analytics/owner(/.*)?$", OWNER_BRANCHES),
            owner(On.ANY, "^/api/clients/(sharing|shared)(/.*)?$", OWNER_CLIENT_SHARING),
            owner(On.ANY, B + "/(api-keys|webhooks|custom-domain|integrations)(/.*)?$", OWNER_INTEGRATIONS),
            owner(On.ANY, "^/api/catalog/central(/.*)?$", OWNER_CENTRAL_CATALOG),

            // ---- Signed-in person's own things (no salon), and the static catalogue.
            member(On.ANY, "^/api/(notifications/(inbox|preferences|device-tokens)|support/tickets|referral|team-permissions)(/.*)?$"),
            member(On.POST, "^/api/(uploads|businesses)$"),
            member(On.READ, "^/api/businesses/(panel|owner)/[^/]+$"),
            member(On.READ, "^/api/notifications/health$"),

            // ---- Roles
            all(On.WRITE, B + "/roles(/.*)?$", ROLE_EDIT),
            all(On.WRITE, "^/api/staff/[^/]+/role$", ROLE_ASSIGN),
            all(On.READ, B + "/roles(/.*)?$", ROLE_VIEW),

            // ---- Time off (own requests; others' are checked by the filter)
            all(On.WRITE, "^/api/time-off$", TIMEOFF_REQUEST),
            all(On.WRITE, "^/api/time-off/[^/]+/approve$", TIMEOFF_APPROVE),
            all(On.WRITE, "^/api/time-off/[^/]+$", TIMEOFF_MANAGE),
            all(On.READ, "^/api/time-off(/.*)?$", TIMEOFF_VIEW),

            // ---- Bookings
            all(On.WRITE, "^/api/bookings/business/\\d+/slot-discounts$", BOOKING_SLOT_DISCOUNTS),
            member(On.READ, "^/api/bookings/business/\\d+/slot-discounts$"),
            all(On.WRITE, "^/api/bookings/business/\\d+/import(/preview)?$", BOOKING_IMPORT),
            all(On.WRITE, "^/api/bookings/package$", BOOKING_MANAGE_ALL, BOOKING_CREATE),
            all(On.WRITE, "^/api/bookings/visit/[^/]+/reschedule$", BOOKING_MANAGE_ALL, BOOKING_MOVE),
            all(On.WRITE, "^/api/bookings/series/[^/]+/cancel$", BOOKING_MANAGE_ALL, BOOKING_CANCEL),
            member(On.WRITE, "^/api/bookings/series-preview$"),
            all(On.WRITE, "^/api/bookings$", BOOKING_CREATE),
            all(On.DELETE, "^/api/bookings/" + ID + "$", BOOKING_CANCEL),
            all(On.WRITE, "^/api/bookings/" + ID + "/cancel$", BOOKING_CANCEL),
            all(On.WRITE, "^/api/bookings/" + ID + "/no-show$", BOOKING_NO_SHOW),
            all(On.WRITE, "^/api/bookings/" + ID + "/confirm$", BOOKING_CONFIRM),
            all(On.WRITE, "^/api/bookings/" + ID + "/complete$", BOOKING_COMPLETE),
            all(On.WRITE, "^/api/bookings/" + ID + "$", BOOKING_EDIT),
            all(On.READ, "^/api/bookings/business/\\d+/clients$", CLIENT_VIEW),
            all(On.WRITE, "^/api/bookings/business/\\d+/services/[^/]+/peak-pricing$", SERVICE_PRICE),
            member(On.READ, "^/api/bookings/business/\\d+/services/[^/]+/peak-pricing$"),
            member(On.READ, "^/api/bookings/package/slots$"),
            any(On.READ, "^/api/bookings(/.*)?$", CALENDAR_VIEW_OWN, CALENDAR_VIEW_ALL),
            any(On.READ, "^/api/notifications/booking/[^/]+$", CALENDAR_VIEW_OWN, CALENDAR_VIEW_ALL),
            any(On.READ, B + "/day-sheet$", CALENDAR_VIEW_OWN, CALENDAR_VIEW_ALL),
            all(On.ANY, B + "/whatsapp-reminders(/.*)?$", BOOKING_REMINDERS),
            // Own calendar link always; anyone's needs calendar.sync_all (the filter).
            any(On.ANY, "^/api/calendar/staff/[^/]+/token(/regenerate)?$", CALENDAR_SYNC, CALENDAR_SYNC_ALL),

            // ---- Waitlist
            all(On.WRITE, "^/api/waitlist/business/\\d+/[^/]+/offer$", WAITLIST_OFFER),
            all(On.WRITE, "^/api/waitlist/business/\\d+(/[^/]+)?$", WAITLIST_MANAGE),
            all(On.READ, "^/api/waitlist/business/\\d+$", WAITLIST_VIEW),

            // ---- Reports
            all(On.ANY, "^/api/analytics/business/\\d+/(dashboard|overview|growth-forecast)$", REPORT_DASHBOARD),
            all(On.ANY, "^/api/analytics/business/\\d+/(revenue|revenue-per-hour|profitability|payment-methods|discounts)$", REPORT_REVENUE),
            all(On.ANY, "^/api/analytics/business/\\d+/(bookings|cancellations|no-shows|booking-lead-time|peak-hours|wait-times|seasonal)$", REPORT_BOOKINGS),
            all(On.ANY, "^/api/analytics/business/\\d+/(services|service-bundles|service-duration)$", REPORT_SERVICES),
            all(On.ANY, "^/api/analytics/business/\\d+/(clients|client-sources|customer-acquisition|customer-retention)$", REPORT_CLIENTS),
            all(On.ANY, "^/api/analytics/business/\\d+/performance$", REPORT_TEAM),
            all(On.ANY, B + "/custom-reports(/.*)?$", REPORT_CUSTOM),
            all(On.ANY, B + "/revenue-plan(/.*)?$", REPORT_REVENUE_PLAN),

            // ---- Sales and till
            all(On.ANY, "^/api/sales/business/\\d+/invoices$", INVOICE_VIEW),
            all(On.ANY, "^/api/sales/business/\\d+/ledger$", FINANCE_LEDGER),
            all(On.READ, "^/api/sales(/.*)?$", SALE_VIEW),
            all(On.WRITE, "^/api/payments/refund(/.*)?$", SALE_REFUND),
            all(On.WRITE, "^/api/sales/[^/]+/refunds$", SALE_REFUND),
            all(On.WRITE, "^/api/sales$", SALE_CREATE),
            all(On.WRITE, "^/api/sales/[^/]+$", SALE_VOID),
            all(On.WRITE, "^/api/payments/checkout/[^/]+$", SALE_CREATE),
            all(On.ANY, "^/api/payment-confirmation$", SALE_CREATE),
            all(On.ANY, B + "/checkout/quote$", SALE_CREATE),
            all(On.WRITE, "^/api/payments/link/[^/]+$", PAYMENT_LINK_CREATE),
            all(On.ANY, B + "/cash-drawer/history$", CASH_DRAWER_HISTORY),
            all(On.READ, B + "/cash-drawer$", CASH_DRAWER_VIEW),
            all(On.WRITE, B + "/cash-drawer/open$", CASH_DRAWER_OPEN),
            all(On.WRITE, B + "/cash-drawer/[^/]+/movements$", CASH_DRAWER_MOVE),
            all(On.WRITE, B + "/cash-drawer/[^/]+/close$", CASH_DRAWER_CLOSE),
            all(On.WRITE, "^/api/gift-cards/[^/]+/redeem$", GIFTCARD_REDEEM),
            all(On.WRITE, "^/api/gift-cards$", GIFTCARD_SELL),
            all(On.READ, "^/api/gift-cards/[^/]+$", GIFTCARD_VIEW),
            all(On.WRITE, B + "/online-sales(/.*)?$", BUSINESS_ONLINE_SALES),
            member(On.READ, B + "/online-sales(/.*)?$"),
            all(On.READ, B + "/shop/orders(/.*)?$", SHOP_ORDER_VIEW),
            all(On.WRITE, B + "/shop/orders(/.*)?$", SHOP_ORDER_HANDLE),
            all(On.WRITE, B + "/shop/products/[^/]+$", PRODUCT_ONLINE),
            all(On.READ, B + "/shop/products$", PRODUCT_VIEW),

            // ---- Finance
            all(On.READ, B + "/payouts(/.*)?$", PAYOUT_VIEW),
            all(On.WRITE, B + "/payouts(/.*)?$", PAYOUT_MANAGE),
            all(On.READ, B + "/deposit-forfeits(/.*)?$", DEPOSIT_VIEW),
            all(On.WRITE, B + "/deposit-forfeits(/.*)?$", DEPOSIT_FORFEIT),
            all(On.ANY, B + "/wallet/(payouts|revenue-split)(/.*)?$", WALLET_VIEW),
            all(On.READ, "^/api/payments(/(business/.*|[^/]+/(status|cancel)))?$", COMMISSION_VIEW),
            all(On.WRITE, "^/api/payments(/(business/.*|[^/]+/(status|cancel)))?$", COMMISSION_PAY),
            all(On.READ, "^/api/staff/business/\\d+/[^/]+/chair-rent(/.*)?$", CHAIR_RENT_VIEW),
            all(On.WRITE, "^/api/staff/business/\\d+/[^/]+/chair-rent(/.*)?$", CHAIR_RENT_MANAGE),
            all(On.WRITE, "^/api/consent-forms(/.*)?$", BUSINESS_CONSENT_FORMS),
            member(On.READ, "^/api/consent-forms(/.*)?$"),
            all(On.WRITE, "^/api/clients/[^/]+/wallet/top-ups/[^/]+/refund$", CLIENT_WALLET_REFUND),
            all(On.READ, "^/api/(commissions|commission-rules)(/.*)?$", COMMISSION_VIEW),
            all(On.WRITE, "^/api/commission-rules(/.*)?$", COMMISSION_RULES),
            all(On.WRITE, "^/api/commissions(/.*)?$", COMMISSION_CANCEL),
            all(On.ANY, B + "/payroll/advances(/.*)?$", PAYROLL_ADVANCES),
            all(On.WRITE, B + "/payroll/\\d+/approve$", PAYROLL_APPROVE),
            all(On.WRITE, B + "/payroll/\\d+/paid$", PAYROLL_MARK_PAID),
            all(On.WRITE, B + "/payroll(/.*)?$", PAYROLL_RUN),
            all(On.READ, B + "/payroll(/.*)?$", PAYROLL_VIEW),
            all(On.ANY, B + "/money-settings(/.*)?$", FINANCE_SETTINGS),
            all(On.READ, B + "/tips(/.*)?$", TIP_VIEW),
            all(On.WRITE, B + "/tips(/.*)?$", TIP_MANAGE),
            all(On.WRITE, B + "/invoices/[^/]+/void$", INVOICE_VOID),
            all(On.WRITE, B + "/invoices(/.*)?$", INVOICE_CREATE),
            all(On.READ, B + "/invoices(/.*)?$", INVOICE_VIEW),
            all(On.ANY, B + "/tax-summary(/.*)?$", TAX_VIEW),
            all(On.READ, B + "/expenses(/.*)?$", EXPENSE_VIEW),
            all(On.POST, B + "/expenses$", EXPENSE_CREATE),
            all(On.PUT, B + "/expenses/[^/]+$", EXPENSE_EDIT),
            all(On.DELETE, B + "/expenses/[^/]+$", EXPENSE_DELETE),
            all(On.ANY, B + "/profit-and-loss(/.*)?$", PNL_VIEW),
            all(On.WRITE, B + "/timesheets/(clock-in|clock-out)$", TIMESHEET_CLOCK),
            member(On.READ, B + "/timesheets/open$"),
            all(On.READ, B + "/timesheets$", TIMESHEET_VIEW),
            all(On.WRITE, B + "/timesheets/\\d+$", TIMESHEET_EDIT),
            member(On.READ, B + "/my-day/earnings$"),

            // ---- Clients
            admin(On.READ, "^/api/clients/business/\\d+/export$", CLIENT_EXPORT),
            admin(On.READ, "^/api/clients/[^/]+/export$", CLIENT_EXPORT),
            all(On.READ, B + "/(client-visits|clients/filter|clients/[^/]+/(crm|fields|record|appointments))$", CLIENT_VIEW),
            all(On.READ, B + "/(loyalty-card/clients|loyalty-cards/[^/]+/holders)$", CLIENT_VIEW),
            all(On.READ, B + "/memberships/members$", MEMBERSHIP_MEMBERS),
            all(On.READ, "^/api/loyalty/business/\\d+/client/.*$", CLIENT_VIEW),
            all(On.WRITE, B + "/clients/[^/]+/block$", CLIENT_BLOCK),
            all(On.WRITE, B + "/(clients/[^/]+/notes|client-notes/[^/]+)$", CLIENT_NOTES),
            all(On.WRITE, B + "/(clients/[^/]+/photos|client-photos/[^/]+)$", CLIENT_PHOTOS),
            all(On.WRITE, B + "/(clients/[^/]+/tags|client-tags(/[^/]+)?)$", CLIENT_TAGS),
            admin(On.WRITE, B + "/(clients/[^/]+/fields|client-fields(/[^/]+)?)$", CLIENT_FIELDS),
            member(On.READ, B + "/(client-tags|client-fields|clients/[^/]+/(alerts|benefits))$"),
            all(On.READ, "^/api/businesses/[^/]+/messages(/.*)?$", MESSAGE_READ),
            all(On.WRITE, "^/api/businesses/[^/]+/messages/conversations/[^/]+/reports$", MESSAGE_REPORT),
            all(On.WRITE, "^/api/businesses/[^/]+/messages(/.*)?$", MESSAGE_SEND),
            all(On.READ, "^/api/clients(/.*)?$", CLIENT_VIEW),
            admin(On.WRITE, "^/api/clients/business/\\d+/import(/preview)?$", CLIENT_IMPORT),
            all(On.WRITE, "^/api/clients/business/\\d+$", CLIENT_CREATE),
            admin(On.DELETE, "^/api/clients/[^/]+/personal-data$", CLIENT_ERASE),
            all(On.WRITE, "^/api/clients/[^/]+/balance/settle$", CLIENT_BALANCE),
            admin(On.DELETE, "^/api/clients/[^/]+$", CLIENT_DELETE),
            admin(On.WRITE, "^/api/clients/[^/]+$", CLIENT_EDIT),
            all(On.ANY, "^/api/invitations(/.*)?$", CLIENT_INVITE),

            // ---- Marketing
            all(On.READ, "^/api/marketing/campaigns(/.*)?$", CAMPAIGN_VIEW),
            all(On.WRITE, "^/api/marketing/campaigns/business/\\d+/[^/]+/queue$", CAMPAIGN_SEND),
            all(On.WRITE, "^/api/marketing/campaigns(/.*)?$", CAMPAIGN_CREATE),
            all(On.READ, "^/api/referrals(/.*)?$", REFERRAL_VIEW),
            all(On.WRITE, "^/api/referrals(/.*)?$", REFERRAL_MANAGE),
            all(On.ANY, B + "/marketing-automation$", AUTOMATION_MANAGE),
            all(On.ANY, B + "/messaging/.*$", MESSAGING_LOG),
            all(On.POST, B + "/stories$", STORY_CREATE),
            all(On.DELETE, B + "/stories/[^/]+$", STORY_DELETE),
            member(On.READ, B + "/stories$"),
            all(On.WRITE, "^/api/promo-codes(/.*)?$", PROMO_MANAGE),
            all(On.READ, "^/api/promo-codes(/.*)?$", PROMO_VIEW),
            all(On.WRITE, B + "/review-requests$", REVIEW_REQUEST_SEND),
            member(On.READ, B + "/review-requests$"),
            member(On.READ, B + "/(marketplace-promotion|favorites/summary)$"),

            // ---- Loyalty
            all(On.WRITE, B + "/loyalty-cards/[^/]+/holders/[^/]+/stamp$", LOYALTY_STAMP),
            all(On.WRITE, B + "/loyalty-cards/[^/]+/holders/[^/]+$", LOYALTY_ENROLL),
            all(On.WRITE, B + "/(loyalty-cards(/.*)?|loyalty-settings|loyalty-tiers)$", LOYALTY_MANAGE),
            all(On.READ, B + "/(loyalty-cards|loyalty-settings|loyalty-tiers)$", LOYALTY_VIEW),
            all(On.WRITE, "^/api/loyalty(/.*)?$", LOYALTY_REDEEM),
            all(On.WRITE, B + "/loyalty-card(/.*)?$", LOYALTY_CLASSIC_CARD),

            // ---- Reviews
            all(On.WRITE, B + "/reviews/[^/]+/report$", REVIEW_REPORT),
            all(On.WRITE, B + "/reviews(/.*)?$", REVIEW_REPLY),
            all(On.READ, B + "/reviews/reports$", REVIEW_REPORTS_VIEW),

            // ---- Services, packages, memberships
            all(On.WRITE, "^/api/services/business/\\d+/discount$", SERVICE_PRICE),
            all(On.WRITE, "^/api/services/[^/]+/discount$", SERVICE_PRICE),
            all(On.WRITE, "^/api/services/(assignments/.*|[^/]+/staff/[^/]+)$", SERVICE_ASSIGN_STAFF),
            all(On.WRITE, "^/api/services/[^/]+/package$", COMBO_MANAGE),
            all(On.WRITE, "^/api/services/[^/]+/business/\\d+/restore$", SERVICE_EDIT),
            all(On.DELETE, "^/api/services/.*$", SERVICE_DELETE),
            all(On.POST, "^/api/services(/business/\\d+)?$", SERVICE_CREATE),
            all(On.PUT, "^/api/services/[^/]+(/business/\\d+)?$", SERVICE_EDIT),
            all(On.WRITE, "^/api/categories(/.*)?$", CATEGORY_MANAGE),
            all(On.WRITE, "^/api/addons(/.*)?$", ADDON_MANAGE),
            member(On.READ, "^/api/(services|categories|addons)(/.*)?$"),
            all(On.POST, "^/api/products/business/\\d+$", PRODUCT_CREATE),
            all(On.PUT, "^/api/products/[^/]+/business/\\d+$", PRODUCT_EDIT),
            all(On.DELETE, "^/api/products/[^/]+/business/\\d+$", PRODUCT_DELETE),
            all(On.READ, "^/api/products(/.*)?$", PRODUCT_VIEW),
            all(On.WRITE, "^/api/packages/business/\\d+/buy$", PACKAGE_SELL),
            all(On.WRITE, "^/api/packages(/.*)?$", PACKAGE_MANAGE),
            all(On.READ, "^/api/packages(/.*)?$", PACKAGE_VIEW),
            all(On.WRITE, B + "/memberships/members/[^/]+/freeze$", MEMBERSHIP_FREEZE),
            all(On.WRITE, B + "/memberships(/.*)?$", MEMBERSHIP_MANAGE),
            all(On.READ, B + "/memberships(/.*)?$", PACKAGE_VIEW),
            all(On.WRITE, "^/api/quick-sale/business/\\d+(/.*)?$", QUICK_SALE_MANAGE),
            all(On.WRITE, "^/api/resource-types/business/\\d+(/.*)?$", RESOURCE_MANAGE),
            member(On.READ, "^/api/(quick-sale|resource-types)/business/\\d+(/.*)?$"),

            // ---- Stock
            all(On.WRITE, B + "/purchase-orders/[^/]+/receive$", PURCHASE_ORDER_RECEIVE),
            all(On.WRITE, B + "/purchase-orders(/.*)?$", PURCHASE_ORDER_MANAGE),
            all(On.READ, B + "/purchase-orders(/.*)?$", PURCHASE_ORDER_VIEW),
            all(On.WRITE, B + "/suppliers(/.*)?$", SUPPLIER_MANAGE),
            all(On.READ, B + "/suppliers(/.*)?$", SUPPLIER_VIEW),
            all(On.WRITE, B + "/stock/adjust$", STOCK_ADJUST),
            all(On.WRITE, B + "/stock/count$", STOCK_COUNT),
            all(On.WRITE, B + "/stock/transfers(/.*)?$", STOCK_TRANSFER),
            all(On.WRITE, B + "/stock/locations(/.*)?$", STOCK_LOCATIONS),
            all(On.READ, B + "/stock/.*$", STOCK_VIEW),
            all(On.WRITE, B + "/services/[^/]+/products$", SERVICE_PRODUCTS),
            all(On.READ, B + "/services/[^/]+/products$", PRODUCT_VIEW),

            // ---- Team
            all(On.WRITE, "^/api/staff$", STAFF_CREATE),
            all(On.POST, "^/api/staff/business/\\d+$", STAFF_CREATE),
            all(On.WRITE, "^/api/staff/[^/]+/invite$", STAFF_INVITE),
            all(On.DELETE, "^/api/staff/[^/]+(/business/\\d+)?$", STAFF_DEACTIVATE),
            all(On.WRITE, "^/api/staff/[^/]+(/business/\\d+)?$", STAFF_EDIT),
            all(On.WRITE, "^/api/staff/[^/]+/visibility$", STAFF_EDIT),
            all(On.WRITE, "^/api/shifts(/.*)?$", STAFF_SCHEDULE),
            member(On.READ, "^/api/(staff|shifts)(/.*)?$"),
            all(On.WRITE, B + "/staff/\\d+/portfolio(/.*)?$", PORTFOLIO_MANAGE),
            member(On.READ, B + "/staff/\\d+/portfolio$"),
            all(On.PUT, B + "/looks/settings$", LOOK_SETTINGS),
            all(On.POST, B + "/looks$", LOOK_CREATE),
            all(On.PUT, B + "/looks/[^/]+$", LOOK_EDIT),
            all(On.DELETE, B + "/looks/[^/]+$", LOOK_DELETE),
            member(On.READ, B + "/looks(/.*)?$"),
            all(On.ANY, B + "/staff-targets(/.*)?$", STAFF_TARGETS),
            all(On.WRITE, B + "/rota(/.*)?$", ROTA_MANAGE),
            member(On.READ, B + "/rota(/.*)?$"),

            // ---- Business settings
            all(On.READ, B + "/notification-settings$", BUSINESS_NOTIFICATIONS),
            any(On.READ, B + "/audit-log$", CALENDAR_VIEW_OWN, CALENDAR_VIEW_ALL),
            member(On.ANY, B + "/hub-events(/read)?$"),
            all(On.WRITE, B + "/(notification-settings|settings/notification-texts)$", BUSINESS_NOTIFICATIONS),
            all(On.WRITE, B + "/google-review-link$", BUSINESS_GOOGLE_REVIEW),
            all(On.WRITE, B + "/settings$", BUSINESS_ONLINE_BOOKING),
            all(On.WRITE, "^/api/staff-assignment/business/\\d+$", BUSINESS_STAFF_ASSIGNMENT),
            member(On.READ, "^/api/staff-assignment/business/\\d+$"),
            all(On.WRITE, B + "/photos(/\\d+)?$", BUSINESS_PHOTOS),
            all(On.WRITE, B + "$", BUSINESS_PROFILE),
            all(On.WRITE, "^/api/onboarding(/.*)?$", BUSINESS_PROFILE),
            all(On.WRITE, "^/api/business-hours(/.*)?$", BUSINESS_HOURS),
            all(On.WRITE, "^/api/business-hours-exceptions(/.*)?$", BUSINESS_CLOSURES),
            member(On.READ, "^/api/(business-hours|business-hours-exceptions|onboarding)(/.*)?$"),
            member(On.READ, B + "(/(settings|settings/notification-texts|readiness|branches|photos|support))?$"));

    /** The rule that decides this request, or null when none does (refused). */
    @Nullable static Rule ruleFor(String method, String path) {
        boolean read = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
        for (Rule rule : RULES) {
            if (applies(rule.on(), method, read) && rule.path().matcher(path).matches()) return rule;
        }
        return null;
    }

    /**
     * Why this request is refused for a team member whose role holds these granular keys, or
     * null when the table lets it through.
     */
    @Nullable public static Denial denial(Set<String> perms, String method, String path) {
        Rule rule = ruleFor(method, path);
        if (rule == null) return new Denial(null, "Your role does not include this");
        return switch (rule.need()) {
            case OWNER -> new Denial(rule.keys()[0].key(), "Only the salon owner can do this");
            case ADMIN -> adminDenial(rule);
            case MEMBER -> null;
            case ALL -> {
                for (TeamPermission k : rule.keys()) {
                    if (!perms.contains(k.key())) yield missing(k);
                }
                yield null;
            }
            case ANY -> {
                for (TeamPermission k : rule.keys()) {
                    if (perms.contains(k.key())) yield null;
                }
                yield missing(rule.keys()[0]);
            }
        };
    }

    private static Denial adminDenial(Rule rule) {
        return new Denial(rule.keys()[0].key(), "Only booqi support (platform admin) can do this");
    }

    /**
     * The refusal for a request only a platform ADMIN may make, whoever the salon user is (the
     * owner is checked by the filter too: owners skip the permission table otherwise). Null for
     * every other request. Cheap pre-test first: the filter calls this on every salon request.
     */
    @Nullable public static Denial adminOnlyDenial(String method, String path) {
        return adminOnlyDenial(method, path, false);
    }

    /**
     * {@code scopedToEntity}: the request names one entity ({@code ?entityId=}), which is how
     * a booking's own history is read. Only the salon-wide activity log listing (no entityId)
     * is admin-only; the controller limits an entityId read to appointment rows.
     */
    @Nullable public static Denial adminOnlyDenial(String method, String path, boolean scopedToEntity) {
        if (path.endsWith("/audit-log") && AUDIT_LOG.matcher(path).matches()) {
            return scopedToEntity ? null : adminDenial(new Rule(On.ANY, AUDIT_LOG, Need.ADMIN, new TeamPermission[] {BUSINESS_AUDIT_LOG}));
        }
        if (!path.contains("client")) return null;
        Rule rule = ruleFor(method, path);
        return rule != null && rule.need() == Need.ADMIN ? adminDenial(rule) : null;
    }

    private static final Pattern AUDIT_LOG = Pattern.compile("^/api/businesses/\\d+/audit-log$");

    static Denial missing(TeamPermission k) {
        return new Denial(k.key(), "Your role does not include \"" + k.label() + "\"");
    }

    /** Every key some rule needs (for the coverage test). */
    static Set<TeamPermission> keysUsedByRules() {
        Set<TeamPermission> out = EnumSet.noneOf(TeamPermission.class);
        for (Rule r : RULES) out.addAll(List.of(r.keys()));
        return out;
    }

    static List<String> describe() {
        List<String> out = new ArrayList<>();
        for (Rule r : RULES) out.add(r.on() + " " + r.path().pattern() + " -> " + r.need() + " " + List.of(r.keys()));
        return out;
    }

    private static boolean applies(On on, String method, boolean read) {
        String m = method.toUpperCase(java.util.Locale.ROOT);
        return switch (on) {
            case ANY -> true;
            case READ -> read;
            case WRITE -> !read;
            case POST -> m.equals("POST");
            case PUT -> m.equals("PUT") || m.equals("PATCH");
            case DELETE -> m.equals("DELETE");
        };
    }
}
