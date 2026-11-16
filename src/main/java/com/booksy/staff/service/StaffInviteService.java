package com.booksy.staff.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.api.StaffAccountApi;
import com.booksy.notification.api.PlatformMessageApi;

/**
 * "ADD AND SEND INVITE": an emailed link a team member opens to get their own sign-in to
 * the salon manager. Accepting creates the account (or proves an existing one with its
 * password) and ties it to the staff record; what they can do there follows the staff
 * record's role (OWNER / MANAGER / STAFF).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StaffInviteService {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;
    private final StaffAccountApi accounts;

    @Value("${app.hub-url:https://srv1946733.hstgr.cloud/manage}")
    private String hubUrl;

    @Value("${staff.invite.ttl-days:7}")
    private int ttlDays;

    /** Sends (or re-sends) the invitation for this team member. Earlier links stop working. */
    @Transactional
    public Map<String, Object> invite(long staffId) {
        Map<String, Object> staff = staffRow(staffId);
        String email = staff.get("email") == null ? "" : String.valueOf(staff.get("email")).trim().toLowerCase();
        if (email.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Add an email address to invite this team member");
        }
        if (staff.get("user_id") != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This team member already has an account");
        }
        long businessId = ((Number) staff.get("business_id")).longValue();

        jdbc.update("UPDATE staff_invites SET revoked_at = NOW() "
                + "WHERE staff_id = ? AND accepted_at IS NULL AND revoked_at IS NULL", staffId);

        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        LocalDateTime expires = LocalDateTime.now().plusDays(ttlDays);
        jdbc.update("INSERT INTO staff_invites (business_id, staff_id, email, token_hash, expires_at) VALUES (?,?,?,?,?)",
                businessId, staffId, email, sha256(token), expires);

        String salon = String.valueOf(staff.get("salon_name"));
        String link = hubUrl.replaceAll("/+$", "") + "/accept-invite?token=" + token;
        // Rendered in the member's (or the salon country's) language by the notification module.
        int queued = messages.sendStaffInvite(email, String.valueOf(staff.get("name")), salon, businessId, link, ttlDays)
                ? 1 : 0;
        log.info("Staff invite for staff id={} business={} queued={}", staffId, businessId, queued);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("staffId", staffId);
        out.put("email", email);
        out.put("sent", queued > 0);
        out.put("expiresAt", expires.toString());
        return out;
    }

    /** What the accept page shows before asking for a password. */
    @Transactional(readOnly = true)
    public Map<String, Object> preview(String token) {
        Map<String, Object> inv = openInvite(token);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("salonName", inv.get("salon_name"));
        out.put("staffName", inv.get("staff_name"));
        out.put("email", inv.get("email"));
        StaffAccountApi.Account existing = accounts.find(String.valueOf(inv.get("email")));
        out.put("accountExists", existing != null);
        return out;
    }

    /**
     * Creates the account, or for an address that already has one, checks its password;
     * then ties it to the team member. Returns the email to sign in with.
     */
    @Transactional
    public Map<String, Object> accept(String token, String firstName, String lastName, String password) {
        Map<String, Object> inv = openInvite(token);
        String email = String.valueOf(inv.get("email"));
        long businessId = ((Number) inv.get("business_id")).longValue();
        long staffId = ((Number) inv.get("staff_id")).longValue();

        StaffAccountApi.Account existing = accounts.find(email);
        long userId;
        if (existing != null) {
            if ("CUSTOMER".equals(existing.role())) {
                // The customer app and the salon manager are different products; one
                // sign-in cannot be both without one of them breaking.
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This email is already used for a booqi customer account. "
                        + "Ask the salon to invite you with a different email.");
            }
            if (!accounts.passwordMatches(email, password)) {
                throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "That is not the password for this account");
            }
            userId = existing.id();
        } else {
            String first = blankToNull(firstName);
            if (first == null) first = String.valueOf(inv.get("staff_name"));
            userId = accounts.createStaffAccount(email, first, blankToNull(lastName), password, businessId);
        }

        Integer clash = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff WHERE business_id = ? AND user_id = ? AND id <> ?",
                Integer.class, businessId, userId, staffId);
        if (clash != null && clash > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This account is already on this salon's team");
        }
        jdbc.update("UPDATE staff SET user_id = ?, updated_at = NOW() WHERE id = ?", userId, staffId);
        jdbc.update("UPDATE staff_invites SET accepted_at = NOW() WHERE token_hash = ?", sha256(token));
        log.info("Staff invite accepted: staff id={} business={} user={}", staffId, businessId, userId);
        return Map.of("email", email, "businessId", businessId);
    }

    private Map<String, Object> openInvite(String token) {
        if (token == null || token.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This invitation link is not valid");
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT i.business_id, i.staff_id, i.email, i.expires_at, i.accepted_at, i.revoked_at, "
                + "s.name AS staff_name, s.is_active, b.name AS salon_name "
                + "FROM staff_invites i JOIN staff s ON s.id = i.staff_id JOIN businesses b ON b.id = i.business_id "
                + "WHERE i.token_hash = ?", sha256(token));
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This invitation link is not valid");
        }
        Map<String, Object> inv = rows.get(0);
        if (inv.get("accepted_at") != null) {
            throw new ResponseStatusException(HttpStatus.GONE, "This invitation was already used — sign in instead");
        }
        if (inv.get("revoked_at") != null || Boolean.FALSE.equals(inv.get("is_active"))) {
            throw new ResponseStatusException(HttpStatus.GONE, "This invitation is no longer valid. Ask the salon for a new one.");
        }
        Object exp = inv.get("expires_at");
        LocalDateTime expires = exp instanceof java.sql.Timestamp ts ? ts.toLocalDateTime() : (LocalDateTime) exp;
        if (expires.isBefore(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.GONE, "This invitation has expired. Ask the salon for a new one.");
        }
        return inv;
    }

    private Map<String, Object> staffRow(long staffId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, s.business_id, s.name, s.email, s.user_id, b.name AS salon_name "
                + "FROM staff s JOIN businesses b ON b.id = s.business_id WHERE s.id = ?", staffId);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Staff member not found");
        return rows.get(0);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    static String sha256(String token) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * LR-03: the salon owner added themselves as staff ("Only me", or under Team with their own
     * email). Link the row to the owner's account so "my calendar" works, as an accepted invite
     * would. Only when the staff email is the owner's sign-in email, the row is unlinked and
     * the owner is not already on this salon's team.
     *
     * @return true when the row was linked
     */
    public boolean linkOwnerIfSelf(long staffId) {
        int n = jdbc.update("UPDATE staff s SET user_id = b.owner_id, updated_at = NOW() "
                + "FROM businesses b JOIN users u ON u.id = b.owner_id "
                + "WHERE s.id = ? AND s.business_id = b.id AND s.user_id IS NULL "
                + "AND s.email IS NOT NULL AND LOWER(TRIM(s.email)) = LOWER(u.email) "
                + "AND NOT EXISTS (SELECT 1 FROM staff o WHERE o.business_id = b.id AND o.user_id = b.owner_id)",
                staffId);
        if (n > 0) log.info("Staff id={} linked to the salon owner's account", staffId);
        return n > 0;
    }
}
