package com.booksy.platform.security;

import static com.booksy.platform.security.TeamPermission.*;

import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The 30 coarse keys used until V421 and the granular keys each one stands for (PERMS-2026-12).
 * V422 rewrote every stored role with {@link #expand}; the same function reads a role an older
 * app saves with the old keys, so it gets exactly the access it had before. Keep in step with
 * the mapping table in {@code V422__granular_permissions.sql} (PermissionMigrationTest checks).
 *
 * <p>{@link #BASE} is what every team member could always do whatever their role (reads no
 * rule named, their own time off, clocking in): every non-owner role gets it.
 */
public final class LegacyPermissions {

    private LegacyPermissions() {}

    /** Every team member had these before granular permissions. */
    public static final Set<TeamPermission> BASE = EnumSet.of(
            CALENDAR_VIEW_OWN, CALENDAR_SYNC, WAITLIST_VIEW, PACKAGE_VIEW, PRODUCT_VIEW, STOCK_VIEW, GIFTCARD_VIEW,
            TIMESHEET_CLOCK, PROMO_VIEW, LOYALTY_VIEW, ROLE_VIEW, TIMEOFF_VIEW, TIMEOFF_REQUEST);

    /** Old key -> the granular keys it allowed on its own. */
    public static final Map<String, Set<TeamPermission>> BUNDLES = new LinkedHashMap<>();

    /** Granular keys an old role had only when it held ALL of these old keys (one rule needed both). */
    public static final Map<TeamPermission, List<String>> COMBOS = new LinkedHashMap<>();

    static {
        BUNDLES.put("CALENDAR_ALL", EnumSet.of(CALENDAR_VIEW_ALL));
        BUNDLES.put("BOOKINGS_CREATE", EnumSet.of(BOOKING_CREATE));
        BUNDLES.put("BOOKINGS_EDIT", EnumSet.of(BOOKING_EDIT, BOOKING_MOVE, BOOKING_CONFIRM, BOOKING_COMPLETE));
        BUNDLES.put("BOOKINGS_CANCEL", EnumSet.of(BOOKING_CANCEL, BOOKING_NO_SHOW));
        BUNDLES.put("BOOKINGS_ALL", EnumSet.of(BOOKING_MANAGE_ALL, BOOKING_REMINDERS, BOOKING_SLOT_DISCOUNTS));
        BUNDLES.put("BOOKING_OVERRIDE", EnumSet.of(BOOKING_CONFLICT_OVERRIDE));
        BUNDLES.put("TILL", EnumSet.of(SALE_CREATE, PAYMENT_LINK_CREATE, CASH_DRAWER_VIEW, CASH_DRAWER_OPEN,
                CASH_DRAWER_MOVE, CASH_DRAWER_CLOSE, GIFTCARD_SELL, GIFTCARD_REDEEM, SHOP_ORDER_VIEW, SHOP_ORDER_HANDLE));
        BUNDLES.put("SALES_DISCOUNT", EnumSet.of(SALE_DISCOUNT));
        BUNDLES.put("SALES_VOID", EnumSet.of(SALE_VOID));
        BUNDLES.put("REFUNDS", EnumSet.of(SALE_REFUND));
        BUNDLES.put("SALES_VIEW", EnumSet.of(SALE_VIEW));
        BUNDLES.put("ANALYTICS", EnumSet.of(REPORT_DASHBOARD, REPORT_REVENUE, REPORT_BOOKINGS, REPORT_SERVICES,
                REPORT_CLIENTS, REPORT_TEAM, REPORT_CUSTOM, REPORT_REVENUE_PLAN));
        BUNDLES.put("MONEY", EnumSet.of(FINANCE_LEDGER, INVOICE_VIEW, INVOICE_CREATE, INVOICE_VOID, PAYOUT_VIEW,
                PAYOUT_MANAGE, WALLET_VIEW, DEPOSIT_VIEW, DEPOSIT_FORFEIT, TIP_VIEW, TIP_MANAGE, TAX_VIEW,
                FINANCE_SETTINGS, EXPENSE_VIEW, EXPENSE_CREATE, EXPENSE_EDIT, EXPENSE_DELETE, PNL_VIEW, CHAIR_RENT_VIEW,
                CHAIR_RENT_MANAGE, CASH_DRAWER_HISTORY, CLIENT_WALLET_REFUND, COMMISSION_VIEW, COMMISSION_RULES,
                COMMISSION_CANCEL, COMMISSION_PAY));
        BUNDLES.put("PAYROLL", EnumSet.of(PAYROLL_VIEW, PAYROLL_RUN, PAYROLL_APPROVE, PAYROLL_MARK_PAID, PAYROLL_ADVANCES));
        BUNDLES.put("CLIENTS_VIEW", EnumSet.of(CLIENT_VIEW, MESSAGE_READ, MESSAGE_SEND, MESSAGE_REPORT, MEMBERSHIP_MEMBERS));
        BUNDLES.put("CLIENTS_MANAGE", EnumSet.of(CLIENT_CREATE, CLIENT_EDIT, CLIENT_DELETE, CLIENT_ERASE, CLIENT_IMPORT,
                CLIENT_NOTES, CLIENT_PHOTOS, CLIENT_TAGS, CLIENT_FIELDS, CLIENT_BALANCE));
        BUNDLES.put("CLIENTS_BLOCK", EnumSet.of(CLIENT_BLOCK));
        BUNDLES.put("CLIENTS_EXPORT", EnumSet.of(CLIENT_EXPORT));
        BUNDLES.put("MARKETING", EnumSet.of(CAMPAIGN_VIEW, CAMPAIGN_CREATE, CAMPAIGN_SEND, AUTOMATION_MANAGE, MESSAGING_LOG,
                PROMO_MANAGE, REFERRAL_VIEW, REFERRAL_MANAGE, REVIEW_REQUEST_SEND, STORY_CREATE, STORY_DELETE,
                LOYALTY_MANAGE, LOYALTY_ENROLL, LOYALTY_STAMP, LOYALTY_REDEEM, CLIENT_INVITE));
        BUNDLES.put("REVIEWS", EnumSet.of(REVIEW_REPLY, REVIEW_REPORTS_VIEW));
        BUNDLES.put("REVIEWS_REPORT", EnumSet.of(REVIEW_REPORT));
        BUNDLES.put("LOOKS_PUBLISH", EnumSet.of(LOOK_CREATE, LOOK_EDIT, LOOK_DELETE, LOOK_SETTINGS, PORTFOLIO_MANAGE));
        BUNDLES.put("CATALOG", EnumSet.of(SERVICE_CREATE, SERVICE_EDIT, SERVICE_DELETE, SERVICE_PRICE, SERVICE_ASSIGN_STAFF,
                SERVICE_PRODUCTS, CATEGORY_MANAGE, ADDON_MANAGE, COMBO_MANAGE, RESOURCE_MANAGE, QUICK_SALE_MANAGE,
                PACKAGE_MANAGE, PACKAGE_SELL, MEMBERSHIP_MANAGE, MEMBERSHIP_FREEZE, PRODUCT_CREATE, PRODUCT_EDIT,
                PRODUCT_DELETE, PRODUCT_ONLINE));
        BUNDLES.put("INVENTORY", EnumSet.of(STOCK_ADJUST, STOCK_COUNT, STOCK_TRANSFER, STOCK_LOCATIONS, SUPPLIER_VIEW,
                SUPPLIER_MANAGE, PURCHASE_ORDER_VIEW, PURCHASE_ORDER_MANAGE, PURCHASE_ORDER_RECEIVE));
        BUNDLES.put("TEAM", EnumSet.of(STAFF_EDIT, STAFF_DEACTIVATE, STAFF_SCHEDULE, ROTA_MANAGE, STAFF_TARGETS,
                CALENDAR_SYNC_ALL, TIMEOFF_MANAGE, TIMEOFF_APPROVE, TIMESHEET_VIEW, TIMESHEET_EDIT));
        BUNDLES.put("TEAM_INVITE", EnumSet.of(STAFF_CREATE, STAFF_INVITE));
        BUNDLES.put("ROLES_MANAGE", EnumSet.of(ROLE_EDIT, ROLE_ASSIGN));
        BUNDLES.put("SETTINGS", EnumSet.of(BUSINESS_PROFILE, BUSINESS_PHOTOS, BUSINESS_NOTIFICATIONS, BUSINESS_CONSENT_FORMS,
                BUSINESS_GOOGLE_REVIEW, BUSINESS_AUDIT_LOG, BUSINESS_STAFF_ASSIGNMENT, LOYALTY_CLASSIC_CARD));
        BUNDLES.put("HOURS", EnumSet.of(BUSINESS_HOURS, BUSINESS_CLOSURES));
        BUNDLES.put("ONLINE_BOOKING", EnumSet.of(BUSINESS_ONLINE_BOOKING, BUSINESS_ONLINE_SALES));

        COMBOS.put(BOOKING_IMPORT, List.of("BOOKINGS_ALL", "BOOKINGS_CREATE"));
    }

    public static boolean isLegacy(String key) {
        return BUNDLES.containsKey(key);
    }

    /**
     * The granular keys a stored role holds: granular keys as they are, old keys turned into
     * their bundles, plus {@link #BASE} when any old key is present (a role saved before V422).
     * Unknown and owner-only keys are dropped.
     */
    public static Set<String> expand(Collection<String> stored) {
        Set<String> out = new TreeSet<>();
        boolean legacy = false;
        for (String k : stored) {
            Set<TeamPermission> bundle = BUNDLES.get(k);
            if (bundle != null) {
                legacy = true;
                for (TeamPermission p : bundle) if (!p.ungrantable()) out.add(p.key());
                continue;
            }
            TeamPermission p = TeamPermission.ofKey(k);
            if (p != null && !p.ungrantable()) out.add(p.key());
        }
        if (legacy) {
            for (TeamPermission p : BASE) out.add(p.key());
            for (Map.Entry<TeamPermission, List<String>> c : COMBOS.entrySet()) {
                if (stored.containsAll(c.getValue())) out.add(c.getKey().key());
            }
        }
        return out;
    }

    /**
     * The old keys an app released before granular permissions looks for: an old key is
     * present when the role holds any key of its bundle. Only for hiding pages in those apps;
     * the server checks the granular keys.
     */
    public static Set<String> legacyKeysFor(Collection<String> granular) {
        Set<String> out = new TreeSet<>();
        for (Map.Entry<String, Set<TeamPermission>> b : BUNDLES.entrySet()) {
            for (TeamPermission p : b.getValue()) {
                if (granular.contains(p.key())) {
                    out.add(b.getKey());
                    break;
                }
            }
        }
        return out;
    }
}
