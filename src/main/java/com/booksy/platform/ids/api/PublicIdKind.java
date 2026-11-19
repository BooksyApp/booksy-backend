package com.booksy.platform.ids.api;

/**
 * Every table whose rows carry a {@code public_id UUID} (V119 appointments, V143 businesses,
 * V147 the rest). The enum IS the allowlist: {@link PublicIds} only ever queries these table
 * names, never one taken from a request.
 *
 * {@code scopeColumn} is the column that ties a row to its tenant (salon). Kinds without one
 * (users, child rows such as sale items) cannot be resolved tenant-scoped; callers authorize
 * them through their parent and use {@link PublicIds#find}.
 */
public enum PublicIdKind {
    BUSINESS("businesses", "id"),
    APPOINTMENT("appointments", "business_id"),
    ADDON("addons", "business_id"),
    BUSINESS_HOURS("business_hours", "business_id"),
    BUSINESS_HOURS_EXCEPTION("business_hours_exceptions", "business_id"),
    BUSINESS_PHOTO("business_photos", "business_id"),
    BUSINESS_ROLE("business_roles", "business_id"),
    CASH_DRAWER_MOVEMENT("cash_drawer_movements", "business_id"),
    CASH_DRAWER_SESSION("cash_drawer_sessions", "business_id"),
    CATEGORY("categories", "business_id"),
    CLIENT("clients", "business_id"),
    CLIENT_FIELD("client_field_defs", "business_id"),
    CLIENT_FAVORITE("client_favorites", "business_id"),
    CLIENT_NOTE("client_notes", "business_id"),
    CLIENT_PHOTO("client_photos", "business_id"),
    CLIENT_TAG("client_tags", "business_id"),
    COMMISSION("commissions", "business_id"),
    COMMISSION_PAYMENT("commission_payments", "business_id"),
    COMMISSION_RULE("commission_rules", "business_id"),
    CONSENT_FORM("consent_forms", "business_id"),
    CONSENT_SUBMISSION("consent_submissions", "business_id"),
    EXPENSE("expenses", "business_id"),
    GIFT_CARD("gift_cards", "business_id"),
    INVITATION("invitations", "business_id"),
    INVOICE("invoices", "business_id"),
    LOYALTY_CARD("loyalty_cards", "business_id"),
    MARKETING_CAMPAIGN("marketing_campaigns", "business_id"),
    MEMBERSHIP("memberships", "business_id"),
    MESSAGE("message_thread_messages", "business_id"),
    MESSAGE_REPORT("message_reports", "business_id"),
    MESSAGE_THREAD("message_threads", "business_id"),
    PAYOUT_BATCH("payout_batches", "business_id"),
    PAYROLL_RUN("payroll_runs", "business_id"),
    PLATFORM_REFERRAL("platform_referrals", "business_id"),
    PRODUCT("products", "business_id"),
    PROMO_CODE("promo_codes", "business_id"),
    PURCHASE_ORDER("purchase_orders", "business_id"),
    QUICK_SALE_ITEM("quick_sale_items", "business_id"),
    RECURRING_BLOCK("recurring_blocks", "business_id"),
    REFERRAL_CODE("referral_codes", "business_id"),
    REFERRAL_USAGE("referral_usages", "business_id"),
    REFUND("refunds", "business_id"),
    RESOURCE_TYPE("resource_types", "business_id"),
    REVIEW("reviews", "business_id"),
    SALE("sales", "business_id"),
    SALON_PROMOTION("salon_promotions", "business_id"),
    SERVICE("services", "business_id"),
    SERVICE_PACKAGE("service_packages", "business_id"),
    SHIFT("shifts", "business_id"),
    STAFF("staff", "business_id"),
    STAFF_ADVANCE("staff_advances", "business_id"),
    STAFF_INVITE("staff_invites", "business_id"),
    STAFF_PORTFOLIO_PHOTO("staff_portfolio_photos", "business_id"),
    STOCK_LOCATION("stock_locations", "business_id"),
    STOCK_MOVEMENT("stock_movements", "business_id"),
    STOCK_TRANSFER("stock_transfers", "business_id"),
    SUPPLIER("suppliers", "business_id"),
    SUPPORT_TICKET("support_tickets", "business_id"),
    TIME_ENTRY("time_entries", "business_id"),
    TIME_OFF("time_off", "business_id"),
    WAITLIST_ENTRY("waitlist_entries", "business_id"),
    // Not tenant-scoped by a column of their own: authorize through the parent.
    USER("users", null),
    ABUSE_CASE("abuse_cases", null),
    ADMIN_NOTE("admin_notes", null),
    CLIENT_LOYALTY_CARD("client_loyalty_cards", null),
    CLIENT_MEMBERSHIP("client_memberships", null),
    CLIENT_PACKAGE("client_packages", null),
    CUSTOMER_PAYMENT_METHOD("customer_payment_methods", null),
    NOTIFICATION_LOG("notification_log", null),
    PAYOUT_ITEM("payout_items", null),
    PAYROLL_LINE("payroll_lines", null),
    PURCHASE_ORDER_LINE("purchase_order_lines", null),
    SALE_ITEM("sale_items", null),
    SALE_PAYMENT("sale_payments", null),
    SUPPORT_MESSAGE("support_messages", null),
    // V152: platform-managed (admin) tables.
    BUSINESS_CATEGORY("business_categories", null),
    FEATURE_FLAG("feature_flags", null),
    BLOCKLIST_ENTRY("blocklist", null);

    private final String table;
    private final String scopeColumn;

    PublicIdKind(String table, String scopeColumn) {
        this.table = table;
        this.scopeColumn = scopeColumn;
    }

    public String table() {
        return table;
    }

    /** The tenant column, or {@code null} when this kind is not tenant-scoped by itself. */
    public String scopeColumn() {
        return scopeColumn;
    }

    public boolean tenantScoped() {
        return scopeColumn != null;
    }
}
