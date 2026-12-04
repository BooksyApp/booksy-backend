package com.booksy.staff.service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.security.LegacyPermissions;
import com.booksy.platform.security.RolePresets;
import com.booksy.platform.security.TeamPermission;

/**
 * A salon's roles. Owner is built in: everything, not editable, not deletable, not given
 * to anyone else. The rest are the owner's to create, change and delete — a role still
 * held by someone cannot be deleted. The write paths need the owner or ROLES_MANAGE
 * (TeamPermissions); nobody but the salon's creator ever holds the Owner role.
 */
@Service
@RequiredArgsConstructor
public class BusinessRoleService {

    private final JdbcTemplate jdbc;

    /**
     * Every permission, in display order (PERMS-2026-12: granular keys such as "booking.cancel").
     * {@code group}, {@code label} and {@code description} stay English (older apps read these
     * names); the AZ / RU text, the module, and the sensitive / owner-only flags ride along.
     */
    public List<Map<String, Object>> catalog() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TeamPermission p : TeamPermission.values()) out.add(permission(p));
        return out;
    }

    /** The same catalogue grouped by module, for the Roles screens. */
    public List<Map<String, Object>> catalogGroups() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map.Entry<String, String[]> g : TeamPermission.MODULES.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("module", g.getKey());
            m.put("group", g.getValue()[0]);
            m.put("groupAz", g.getValue()[1]);
            m.put("groupRu", g.getValue()[2]);
            List<Map<String, Object>> perms = new ArrayList<>();
            for (TeamPermission p : TeamPermission.values()) {
                if (p.module().equals(g.getKey())) perms.add(permission(p));
            }
            m.put("permissions", perms);
            out.add(m);
        }
        return out;
    }

    /** The preset roles as templates: system key -> granular keys (Owner = every key). */
    public Map<String, Object> presets() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("OWNER", List.copyOf(RolePresets.everything()));
        for (Map.Entry<String, Set<String>> e : RolePresets.PRESETS.entrySet()) out.put(e.getKey(), List.copyOf(e.getValue()));
        return out;
    }

    private static Map<String, Object> permission(TeamPermission p) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", p.key());
        m.put("module", p.module());
        m.put("group", p.group());
        m.put("label", p.label());
        m.put("description", p.description());
        m.put("groupAz", p.groupAz());
        m.put("labelAz", p.labelAz());
        m.put("descriptionAz", p.descriptionAz());
        m.put("groupRu", p.groupRu());
        m.put("labelRu", p.labelRu());
        m.put("descriptionRu", p.descriptionRu());
        m.put("sensitive", p.sensitive());
        m.put("ownerOnly", p.ownerOnly());
        m.put("adminOnly", p.adminOnly());
        return m;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(long businessId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT r.id, r.name, r.description, r.permissions, r.is_owner, r.is_default, r.system_key, "
                + "COALESCE(ARRAY_AGG(s.id ORDER BY s.id) FILTER (WHERE s.id IS NOT NULL), '{}') AS member_ids "
                + "FROM business_roles r LEFT JOIN staff s ON s.role_id = r.id AND s.is_active = TRUE "
                + "WHERE r.business_id = ? GROUP BY r.id ORDER BY r.is_owner DESC, r.id", businessId);
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) out.add(toDto(r));
        return out;
    }

    @Transactional
    public Map<String, Object> create(long businessId, Map<String, Object> body) {
        String name = name(body);
        requireFreeName(businessId, name, null);
        Long id = jdbc.queryForObject(
                "INSERT INTO business_roles (business_id, name, description, permissions) VALUES (?,?,?,?) RETURNING id",
                Long.class, businessId, name, description(body), permissionsArray(body));
        if (Boolean.TRUE.equals(body.get("isDefault"))) makeDefault(businessId, id);
        return get(businessId, id);
    }

    @Transactional
    public Map<String, Object> update(long businessId, long roleId, Map<String, Object> body) {
        Map<String, Object> role = row(businessId, roleId);
        if (Boolean.TRUE.equals(role.get("is_owner"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The Owner role always has everything and cannot be changed");
        }
        String name = name(body);
        requireFreeName(businessId, name, roleId);
        jdbc.update("UPDATE business_roles SET name = ?, description = ?, permissions = ?, updated_at = NOW() WHERE id = ?",
                name, description(body), permissionsArray(body), roleId);
        if (Boolean.TRUE.equals(body.get("isDefault"))) makeDefault(businessId, roleId);
        return get(businessId, roleId);
    }

    @Transactional
    public void delete(long businessId, long roleId) {
        Map<String, Object> role = row(businessId, roleId);
        if (Boolean.TRUE.equals(role.get("is_owner"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The Owner role cannot be deleted");
        }
        Integer used = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE role_id = ?", Integer.class, roleId);
        if (used != null && used > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "\"" + role.get("name") + "\" is used by " + used + (used == 1 ? " team member" : " team members")
                    + ". Give them another role first.");
        }
        if (Boolean.TRUE.equals(role.get("is_default"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "New team members get this role. Make another role the default first.");
        }
        jdbc.update("DELETE FROM business_roles WHERE id = ?", roleId);
    }

    /** Give a team member one of the salon's roles. */
    @Transactional
    public Map<String, Object> assign(long staffId, long roleId) {
        Map<String, Object> staff = jdbc.queryForList(
                "SELECT business_id FROM staff WHERE id = ?", staffId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff not found with id: " + staffId));
        long businessId = ((Number) staff.get("business_id")).longValue();
        Map<String, Object> role = row(businessId, roleId);
        Integer holdsOwner = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff s JOIN business_roles r ON r.id = s.role_id WHERE s.id = ? AND r.is_owner",
                Integer.class, staffId);
        if (holdsOwner != null && holdsOwner > 0 && !Boolean.TRUE.equals(role.get("is_owner"))) {
            // ROLES-2026-12: a team member who may edit roles must not demote the owner.
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The owner's role cannot be changed");
        }
        if (Boolean.TRUE.equals(role.get("is_owner"))) {
            Integer current = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND role_id = ?",
                    Integer.class, staffId, roleId);
            if (current == null || current == 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Owner is the person who created the salon. Give a role with every permission instead.");
            }
        }
        jdbc.update("UPDATE staff SET role_id = ?, role = ?, updated_at = NOW() WHERE id = ?",
                roleId, Boolean.TRUE.equals(role.get("is_owner")) ? "OWNER" : "STAFF", staffId);
        return get(businessId, roleId);
    }

    /** The role with this old tier name (OWNER / MANAGER / STAFF), for callers that still send one. */
    public long roleIdForTier(long staffId, String tier) {
        String t = tier == null ? "STAFF" : tier.trim().toUpperCase();
        Long id = jdbc.query(
                "SELECT r.id FROM business_roles r JOIN staff s ON s.business_id = r.business_id WHERE s.id = ? "
                + "ORDER BY CASE WHEN ? = 'OWNER' AND r.is_owner THEN 0 "
                + "WHEN ? = 'MANAGER' AND LOWER(r.name) = 'manager' THEN 0 "
                + "WHEN ? = 'STAFF' AND r.is_default THEN 0 ELSE 1 END, r.id LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, staffId, t, t, t);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff not found with id: " + staffId);
        return id;
    }

    private void makeDefault(long businessId, long roleId) {
        Map<String, Object> role = row(businessId, roleId);
        if (Boolean.TRUE.equals(role.get("is_owner"))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The Owner role cannot be the default");
        }
        jdbc.update("UPDATE business_roles SET is_default = FALSE WHERE business_id = ? AND id <> ?", businessId, roleId);
        jdbc.update("UPDATE business_roles SET is_default = TRUE WHERE id = ?", roleId);
    }

    private Map<String, Object> get(long businessId, long roleId) {
        return list(businessId).stream().filter(r -> ((Number) r.get("id")).longValue() == roleId).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Role not found"));
    }

    private Map<String, Object> row(long businessId, long roleId) {
        return jdbc.queryForList("SELECT * FROM business_roles WHERE id = ? AND business_id = ?", roleId, businessId)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Role not found"));
    }

    private void requireFreeName(long businessId, String name, Long exceptId) {
        Integer taken = jdbc.queryForObject(
                "SELECT COUNT(*) FROM business_roles WHERE business_id = ? AND LOWER(name) = LOWER(?) AND id <> COALESCE(?, -1)",
                Integer.class, businessId, name, exceptId);
        if (taken != null && taken > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "There is already a role called \"" + name + "\"");
        }
    }

    private static String name(Map<String, Object> body) {
        Object n = body.get("name");
        String name = n == null ? "" : String.valueOf(n).trim();
        if (name.isEmpty() || name.length() > 60) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Give the role a name (up to 60 characters)");
        }
        return name;
    }

    private static String description(Map<String, Object> body) {
        Object d = body.get("description");
        if (d == null || String.valueOf(d).isBlank()) return null;
        String s = String.valueOf(d).trim();
        return s.length() > 255 ? s.substring(0, 255) : s;
    }

    /**
     * The granular keys to store. Old coarse keys (an app released before PERMS-2026-12) are
     * expanded into their bundles; owner-only keys are refused: no role can hold them.
     */
    private java.sql.Array permissionsArray(Map<String, Object> body) {
        Set<String> given = new LinkedHashSet<>();
        if (body.get("permissions") instanceof List<?> list) {
            for (Object o : list) {
                String key = String.valueOf(o);
                if (!TeamPermission.isKnown(key)) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown permission: " + key);
                }
                TeamPermission p = TeamPermission.ofKey(key);
                if (p != null && p.adminOnly()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "\"" + p.label() + "\" is only for booqi support and cannot be given to a role");
                }
                if (p != null && p.ownerOnly()) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "\"" + p.label() + "\" belongs to the salon owner and cannot be given to a role");
                }
                given.add(key);
            }
        }
        Set<String> perms = LegacyPermissions.expand(given);
        return jdbc.execute((java.sql.Connection c) -> c.createArrayOf("text", perms.toArray()));
    }

    private static Map<String, Object> toDto(Map<String, Object> r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.get("id"));
        m.put("name", r.get("name"));
        m.put("description", r.get("description"));
        m.put("isOwner", r.get("is_owner"));
        m.put("isDefault", r.get("is_default"));
        // OWNER / MANAGER (shown as Administrator) / SPECIALIST for the seeded roles (null for
        // the salon's own): the apps translate a seeded role's name and description by it.
        m.put("systemKey", r.get("system_key"));
        m.put("permissions", Boolean.TRUE.equals(r.get("is_owner"))
                ? List.copyOf(RolePresets.everything())
                : List.copyOf(LegacyPermissions.expand(toList(r.get("permissions")).stream().map(String::valueOf).toList())));
        List<Object> members = toList(r.get("member_ids"));
        m.put("memberIds", members);
        m.put("memberCount", members.size());
        return m;
    }

    private static List<Object> toList(Object sqlArray) {
        try {
            if (sqlArray instanceof java.sql.Array a) return Arrays.asList((Object[]) a.getArray());
        } catch (java.sql.SQLException e) {
            throw new IllegalStateException(e);
        }
        return List.of();
    }
}
