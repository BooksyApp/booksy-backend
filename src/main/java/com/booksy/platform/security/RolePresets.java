package com.booksy.platform.security;

import static com.booksy.platform.security.TeamPermission.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The preset roles a salon starts with, as granular keys: Owner (everything), Administrator
 * (system key MANAGER) and Specialist (V446, ROLES-2026-12-04). {@code seed_business_roles} in
 * V446 stores the same sets (PermissionMigrationTest checks), and the Roles screens offer them
 * as templates. Receptionist and Cashier no longer exist.
 */
public final class RolePresets {

    private RolePresets() {}

    /** The V421 Manager/Specialist presets in the old keys, for the equivalence tests. */
    public static final Map<String, Set<String>> LEGACY = new LinkedHashMap<>();

    /** system_key -> granular keys. OWNER is every key and is not listed. */
    public static final Map<String, Set<String>> PRESETS = new LinkedHashMap<>();

    static {
        LEGACY.put("MANAGER", Set.of("CALENDAR_ALL", "BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL", "BOOKINGS_ALL",
                "BOOKING_OVERRIDE", "TILL", "SALES_DISCOUNT", "SALES_VOID", "REFUNDS", "SALES_VIEW", "ANALYTICS", "MONEY",
                "PAYROLL", "CLIENTS_VIEW", "CLIENTS_MANAGE", "CLIENTS_BLOCK", "CLIENTS_EXPORT", "MARKETING", "REVIEWS",
                "REVIEWS_REPORT", "LOOKS_PUBLISH", "CATALOG", "INVENTORY", "TEAM", "TEAM_INVITE", "SETTINGS", "HOURS",
                "ONLINE_BOOKING"));
        LEGACY.put("SPECIALIST", Set.of("BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL", "TILL", "SALES_DISCOUNT",
                "CLIENTS_VIEW", "CLIENTS_MANAGE"));

        PRESETS.put("MANAGER", keys(
            "booking.cancel", "booking.complete", "booking.confirm", "booking.conflict_override",
            "booking.create", "booking.edit", "booking.manage_all", "booking.move", "booking.no_show",
            "booking.reminders", "booking.slot_discounts", "business.closures", "business.photos",
            "calendar.sync", "calendar.view_all", "calendar.view_own", "campaign.view", "cash_drawer.close",
            "cash_drawer.history", "cash_drawer.move", "cash_drawer.open", "cash_drawer.view", "client.balance",
            "client.block", "client.create", "client.invite", "client.notes", "client.photos", "client.tags",
            "client.view", "giftcard.redeem", "giftcard.sell", "giftcard.view", "loyalty.enroll",
            "loyalty.redeem", "loyalty.stamp", "loyalty.view", "membership.freeze", "membership.members",
            "message.read", "message.report", "message.send", "package.sell", "package.view",
            "payment_link.create", "product.view", "promo.view", "report.bookings", "report.dashboard",
            "review.reply", "review.reports_view", "review_request.send", "role.view", "rota.manage",
            "sale.create", "sale.discount", "sale.view", "service.assign_staff", "service.create",
            "service.edit", "shop_order.handle", "shop_order.view", "staff.invite", "staff.schedule",
            "stock.view", "story.create", "timeoff.approve", "timeoff.manage", "timeoff.request",
            "timeoff.view", "timesheet.clock", "timesheet.view", "waitlist.manage", "waitlist.offer",
            "waitlist.view"));
        PRESETS.put("SPECIALIST", keys(
            "booking.cancel", "booking.complete", "booking.confirm", "booking.create", "booking.edit",
            "booking.move", "booking.no_show", "calendar.sync", "calendar.view_own", "client.create",
            "client.notes", "client.photos", "client.tags", "client.view", "commission.view", "giftcard.redeem",
            "look.create", "look.edit", "loyalty.stamp", "loyalty.view", "membership.members", "message.read",
            "message.report", "message.send", "package.view", "portfolio.manage", "product.view", "role.view",
            "sale.create", "sale.discount", "shop_order.view", "stock.view", "timeoff.request", "timeoff.view",
            "timesheet.clock", "tip.view", "waitlist.view"));
    }

    private static Set<String> keys(String... keys) {
        return Collections.unmodifiableSet(new TreeSet<>(Arrays.asList(keys)));
    }

    /** Every key a role may hold (all but the owner-only ones). */
    public static Set<String> assignable() {
        Set<String> out = new TreeSet<>();
        for (TeamPermission p : EnumSet.allOf(TeamPermission.class)) if (!p.ungrantable()) out.add(p.key());
        return out;
    }

    /** Every key, for the Owner role. */
    public static Set<String> everything() {
        Set<String> out = new TreeSet<>();
        Arrays.stream(TeamPermission.values()).filter(p -> !p.adminOnly()).forEach(p -> out.add(p.key()));
        return out;
    }
}
