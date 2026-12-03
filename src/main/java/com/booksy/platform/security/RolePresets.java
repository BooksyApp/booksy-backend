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
 * The preset roles a salon starts with (PERMS-2026-12), as granular keys. Each is the old
 * preset's exact access (V421) plus what the old keys could not express (the waitlist).
 * {@code seed_business_roles} in V422 stores the same sets (PermissionMigrationTest checks),
 * and the Roles screens offer them as templates.
 */
public final class RolePresets {

    private RolePresets() {}

    /** The V421 presets in the old keys, for the equivalence tests. */
    public static final Map<String, Set<String>> LEGACY = new LinkedHashMap<>();

    /** system_key -> granular keys. OWNER is every key and is not listed. */
    public static final Map<String, Set<String>> PRESETS = new LinkedHashMap<>();

    static {
        LEGACY.put("MANAGER", Set.of("CALENDAR_ALL", "BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL", "BOOKINGS_ALL",
                "BOOKING_OVERRIDE", "TILL", "SALES_DISCOUNT", "SALES_VOID", "REFUNDS", "SALES_VIEW", "ANALYTICS", "MONEY",
                "PAYROLL", "CLIENTS_VIEW", "CLIENTS_MANAGE", "CLIENTS_BLOCK", "CLIENTS_EXPORT", "MARKETING", "REVIEWS",
                "REVIEWS_REPORT", "LOOKS_PUBLISH", "CATALOG", "INVENTORY", "TEAM", "TEAM_INVITE", "SETTINGS", "HOURS",
                "ONLINE_BOOKING"));
        LEGACY.put("RECEPTIONIST", Set.of("CALENDAR_ALL", "BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL",
                "BOOKINGS_ALL", "BOOKING_OVERRIDE", "TILL", "SALES_DISCOUNT", "SALES_VIEW", "CLIENTS_VIEW", "CLIENTS_MANAGE",
                "REVIEWS"));
        LEGACY.put("SPECIALIST", Set.of("BOOKINGS_CREATE", "BOOKINGS_EDIT", "BOOKINGS_CANCEL", "TILL", "SALES_DISCOUNT",
                "CLIENTS_VIEW", "CLIENTS_MANAGE"));
        LEGACY.put("CASHIER", Set.of("CALENDAR_ALL", "TILL", "SALES_DISCOUNT", "SALES_VOID", "SALES_VIEW", "CLIENTS_VIEW"));

        PRESETS.put("MANAGER", with("MANAGER", WAITLIST_MANAGE, WAITLIST_OFFER));
        PRESETS.put("RECEPTIONIST", with("RECEPTIONIST", WAITLIST_MANAGE, WAITLIST_OFFER));
        PRESETS.put("SPECIALIST", with("SPECIALIST"));
        PRESETS.put("CASHIER", with("CASHIER"));
    }

    private static Set<String> with(String legacy, TeamPermission... extra) {
        Set<String> out = new TreeSet<>(LegacyPermissions.expand(LEGACY.get(legacy)));
        for (TeamPermission p : extra) out.add(p.key());
        return Collections.unmodifiableSet(out);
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
