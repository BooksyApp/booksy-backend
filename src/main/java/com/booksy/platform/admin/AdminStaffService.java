package com.booksy.platform.admin;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Read-only view of every salon's team members for the back office. Crosses tenants on purpose
 * (like {@link PlatformAdminService}); exposes no password or token data.
 */
@Service
@RequiredArgsConstructor
public class AdminStaffService {

    static final Set<String> STATUSES = Set.of("NO_ACCOUNT", "INVITED", "ACTIVE", "INACTIVE");

    private final JdbcTemplate jdbc;

    // The account state, computed once and reused for the status filter and the output.
    private static final String STATE = "CASE "
            + "WHEN s.user_id IS NOT NULL AND u.is_active IS NOT FALSE AND s.is_active IS NOT FALSE THEN 'ACTIVE' "
            + "WHEN s.user_id IS NOT NULL THEN 'INACTIVE' "
            + "WHEN i.id IS NOT NULL AND i.queued THEN 'INVITED' "
            + "ELSE 'NO_ACCOUNT' END";

    private static final String FROM = " FROM staff s "
            + "JOIN businesses b ON b.id = s.business_id "
            + "LEFT JOIN users u ON u.id = s.user_id "
            + "LEFT JOIN business_roles br ON br.id = s.role_id "
            + "LEFT JOIN LATERAL (SELECT id, created_at, expires_at, queued FROM staff_invites "
            + "  WHERE staff_id = s.id AND revoked_at IS NULL AND accepted_at IS NULL "
            + "  ORDER BY created_at DESC, id DESC LIMIT 1) i ON TRUE ";

    @Transactional(readOnly = true)
    public Map<String, Object> list(String search, Long businessId, String status, int page, int size) {
        String st = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (st != null && !STATUSES.contains(st)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "status must be one of " + STATUSES);
        }
        int p = Math.max(page, 0);
        int sz = Math.min(Math.max(size, 1), 100);

        StringBuilder where = new StringBuilder(" WHERE TRUE");
        List<Object> args = new ArrayList<>();
        if (search != null && !search.isBlank()) {
            String like = "%" + search.trim().toLowerCase(Locale.ROOT).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (LOWER(s.name) LIKE ? OR LOWER(COALESCE(s.email,'')) LIKE ? "
                    + "OR COALESCE(s.phone,'') LIKE ? OR LOWER(b.name) LIKE ?)");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (businessId != null) {
            where.append(" AND s.business_id = ?");
            args.add(businessId);
        }
        if (st != null) {
            where.append(" AND ").append(STATE).append(" = ?");
            args.add(st);
        }

        Long total = jdbc.queryForObject("SELECT COUNT(*)" + FROM + where, Long.class, args.toArray());

        List<Object> rowArgs = new ArrayList<>(args);
        rowArgs.add(sz);
        rowArgs.add((long) p * sz);
        List<Map<String, Object>> items = jdbc.query(
                "SELECT s.public_id AS staff_pid, s.name, s.email, s.phone, COALESCE(br.name, s.role) AS role_name, "
                + "b.public_id AS biz_pid, b.name AS biz_name, " + STATE + " AS state, s.platform, "
                + "i.created_at AS invited_at, i.expires_at AS invite_expires_at, s.created_at, "
                + "(SELECT MAX(rt.created_at) FROM refresh_tokens rt WHERE rt.user_id = s.user_id) AS last_login_at"
                + FROM + where + " ORDER BY s.created_at DESC NULLS LAST, s.id DESC LIMIT ? OFFSET ?",
                (rs, n) -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", String.valueOf(rs.getObject("staff_pid")));
                    m.put("name", rs.getString("name"));
                    m.put("email", rs.getString("email"));
                    m.put("phone", rs.getString("phone"));
                    m.put("roleName", rs.getString("role_name"));
                    Map<String, Object> salon = new LinkedHashMap<>();
                    salon.put("publicId", String.valueOf(rs.getObject("biz_pid")));
                    salon.put("name", rs.getString("biz_name"));
                    m.put("salon", salon);
                    String state = rs.getString("state");
                    m.put("accountStatus", state);
                    Timestamp invitedAt = rs.getTimestamp("invited_at");
                    Timestamp exp = rs.getTimestamp("invite_expires_at");
                    boolean invited = "INVITED".equals(state);
                    m.put("invitedAt", iso(invitedAt));
                    m.put("inviteExpiresAt", invited ? iso(exp) : null);
                    m.put("inviteExpired", invited && exp != null && exp.toLocalDateTime().isBefore(java.time.LocalDateTime.now()));
                    m.put("platform", rs.getString("platform"));
                    m.put("lastLoginAt", iso(rs.getTimestamp("last_login_at")));
                    m.put("createdAt", iso(rs.getTimestamp("created_at")));
                    return m;
                }, rowArgs.toArray());

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("items", items);
        out.put("page", p);
        out.put("size", sz);
        out.put("total", total == null ? 0 : total);
        return out;
    }

    private static String iso(Timestamp t) {
        return t == null ? null : t.toLocalDateTime().toString();
    }
}
