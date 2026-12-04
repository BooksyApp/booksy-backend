package com.booksy.platform.admin;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * MULTI-ROLE: the derived "what is this account" answer for the back office, read from the same two facts the tenant
 * filter trusts (owned salon, staff row). {@code users.role} stays on the row untouched as the legacy label; this adds
 * {@code contexts}: {@code {customer, ownedSalons:[{id,name,status}], teamSalons:[{id,name,roleName,active}], isAdmin}}.
 * Salon ids are internal here; the controllers' {@code @IdsOut} turns them into public ids.
 */
final class AdminUserContexts {

    private AdminUserContexts() {}

    /** Contexts of one account. */
    static Map<String, Object> forUser(JdbcTemplate jdbc, long userId, String role) {
        return forUsers(jdbc, Map.of(userId, role)).get(userId);
    }

    /** Contexts of many accounts with two queries (no per-row lookups); every asked id has an entry. */
    static Map<Long, Map<String, Object>> forUsers(JdbcTemplate jdbc, Map<Long, String> rolesByUserId) {
        Map<Long, List<Map<String, Object>>> owned = new HashMap<>();
        Map<Long, List<Map<String, Object>>> team = new HashMap<>();
        if (!rolesByUserId.isEmpty()) {
            Object[] ids = rolesByUserId.keySet().toArray();
            String in = String.join(",", java.util.Collections.nCopies(ids.length, "?"));
            jdbc.query("SELECT owner_id, id, name, status FROM businesses WHERE owner_id IN (" + in + ") ORDER BY id", rs -> {
                owned.computeIfAbsent(rs.getLong("owner_id"), k -> new ArrayList<>())
                        .add(row("id", rs.getLong("id"), "name", rs.getString("name"), "status", rs.getString("status")));
            }, ids);
            jdbc.query("SELECT s.user_id, b.id, b.name, r.name AS role_name, s.is_active FROM staff s "
                    + "JOIN businesses b ON b.id = s.business_id LEFT JOIN business_roles r ON r.id = s.role_id "
                    + "WHERE s.user_id IN (" + in + ") AND b.owner_id IS DISTINCT FROM s.user_id ORDER BY s.id", rs -> {
                team.computeIfAbsent(rs.getLong("user_id"), k -> new ArrayList<>())
                        .add(row("id", rs.getLong("id"), "name", rs.getString("name"),
                                "roleName", rs.getString("role_name"), "active", rs.getBoolean("is_active")));
            }, ids);
        }
        Map<Long, Map<String, Object>> out = new LinkedHashMap<>();
        rolesByUserId.forEach((id, role) -> out.put(id, build(role, owned.get(id), team.get(id))));
        return out;
    }

    /** The mapping itself, free of SQL: customer is true for everyone but an administrator. */
    static Map<String, Object> build(String role, Collection<Map<String, Object>> owned, Collection<Map<String, Object>> team) {
        boolean admin = "ADMIN".equalsIgnoreCase(role);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("customer", !admin);
        m.put("ownedSalons", admin || owned == null ? List.of() : List.copyOf(owned));
        m.put("teamSalons", admin || team == null ? List.of() : List.copyOf(team));
        m.put("isAdmin", admin);
        return m;
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
