package com.booksy.staff.service;

import java.util.ArrayList;
import java.util.List;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.staff.api.MembershipApi;

/** The same two facts the tenant filter trusts: {@code businesses.owner_id} and active {@code staff.user_id} rows. */
@Service
@RequiredArgsConstructor
public class MembershipApiImpl implements MembershipApi {

    private final JdbcTemplate jdbc;
    private final StaffInviteService invites;

    @Override
    @Transactional(readOnly = true)
    public List<Salon> salons(long userId) {
        List<Salon> out = new ArrayList<>();
        jdbc.query("SELECT id, name FROM businesses WHERE owner_id = ? ORDER BY id", rs -> {
            out.add(new Salon(rs.getLong("id"), rs.getString("name"), "OWNER", "Owner", List.of()));
        }, userId);
        jdbc.query("SELECT b.id, b.name, r.name AS role_name, r.is_owner, r.permissions FROM staff s "
                + "JOIN businesses b ON b.id = s.business_id LEFT JOIN business_roles r ON r.id = s.role_id "
                + "WHERE s.user_id = ? AND s.is_active = TRUE AND b.owner_id IS DISTINCT FROM ? ORDER BY s.id", rs -> {
            List<String> perms = new ArrayList<>();
            java.sql.Array arr = rs.getArray("permissions");
            if (arr != null) {
                for (Object o : (Object[]) arr.getArray()) perms.add(String.valueOf(o));
            }
            boolean owner = rs.getBoolean("is_owner");
            out.add(new Salon(rs.getLong("id"), rs.getString("name"), owner ? "OWNER" : "TEAM",
                    rs.getString("role_name"), owner ? List.of() : List.copyOf(perms)));
        }, userId, userId);
        return out;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean ownsSalon(long userId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE owner_id = ?", Integer.class, userId);
        return n != null && n > 0;
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasSalonAccess(long userId) {
        Integer n = jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM businesses WHERE owner_id = ?) "
                + "+ (SELECT COUNT(*) FROM staff WHERE user_id = ? AND is_active = TRUE)", Integer.class, userId, userId);
        return n != null && n > 0;
    }

    @Override
    @Transactional(readOnly = true)
    public List<PendingInvite> pendingInvites(String email) {
        if (email == null || email.isBlank()) return List.of();
        return jdbc.query("SELECT i.id, i.business_id, b.name FROM staff_invites i "
                + "JOIN staff s ON s.id = i.staff_id JOIN businesses b ON b.id = i.business_id "
                + "WHERE LOWER(i.email) = LOWER(?) AND i.accepted_at IS NULL AND i.revoked_at IS NULL "
                + "AND i.expires_at > NOW() AND s.is_active = TRUE AND s.user_id IS NULL ORDER BY i.id",
                (rs, n) -> new PendingInvite(rs.getLong("id"), rs.getLong("business_id"), rs.getString("name")),
                email.trim());
    }

    @Override
    public PendingInvite acceptInvite(long inviteId, long userId, String accountEmail) {
        return invites.acceptSignedIn(inviteId, userId, accountEmail);
    }
}
