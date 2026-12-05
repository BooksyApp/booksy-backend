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
import com.booksy.staff.api.MembershipApi;

/**
 * "ADD AND SEND INVITE": an emailed link a team member opens to get their own sign-in to
 * the salon manager. Accepting creates the account (or proves an existing one with its
 * password) and ties it to the staff record; what they can do there follows the staff
 * record's role (OWNER / MANAGER / STAFF).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class StaffInviteService implements com.booksy.staff.api.StaffInviteApi {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcTemplate jdbc;
    private final PlatformMessageApi messages;
    private final StaffAccountApi accounts;

    /** Optional so a bare service (tests) still builds. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.growth.api.AndroidTesterApi androidTesters;

    @Value("${app.hub-url:https://business.getbooqi.tech}")
    private String hubUrl;

    @Value("${staff.invite.ttl-days:7}")
    private int ttlDays;

    /** Sends (or re-sends) the invitation for this team member. Earlier links stop working. */
    @Transactional
    public Map<String, Object> invite(long staffId) {
        return invite(staffId, null);
    }

    @Override
    public Map<String, Object> inviteStaff(long staffId) {
        return invite(staffId, null);
    }

    /** IOS / ANDROID (case-insensitive), anything else is null (legacy). Kept for the stored column; no longer decides anything. */
    public static String normalizePlatform(String platform) {
        if (platform == null) return null;
        String p = platform.trim().toUpperCase(java.util.Locale.ROOT);
        return p.equals("IOS") || p.equals("ANDROID") ? p : null;
    }

    /**
     * As {@link #invite(long)}. The platform argument is accepted and ignored (older hub builds still send it):
     * every invited address is queued for the Android tester list, whatever phone the member has.
     */
    @Transactional
    public Map<String, Object> invite(long staffId, String ignoredPlatform) {
        Map<String, Object> staff = staffRow(staffId);
        String platform = normalizePlatform((String) staff.get("platform"));
        String email = staff.get("email") == null ? "" : String.valueOf(staff.get("email")).trim().toLowerCase();
        if (email.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Add an email address to invite this team member");
        }
        if (staff.get("user_id") != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This team member already has an account");
        }
        long businessId = ((Number) staff.get("business_id")).longValue();
        requireNoExistingAccount(businessId, email);

        jdbc.update("UPDATE staff_invites SET revoked_at = NOW() "
                + "WHERE staff_id = ? AND accepted_at IS NULL AND revoked_at IS NULL", staffId);

        byte[] raw = new byte[32];
        RANDOM.nextBytes(raw);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
        LocalDateTime expires = LocalDateTime.now().plusDays(ttlDays);
        jdbc.update("INSERT INTO staff_invites (business_id, staff_id, email, token_hash, expires_at) "
                + "VALUES (?,?,?,?,?)",
                businessId, staffId, email, sha256(token), expires);

        String salon = String.valueOf(staff.get("salon_name"));
        String link = hubUrl.replaceAll("/+$", "") + "/accept-invite?token=" + token;
        queueAndroidTester(email, String.valueOf(staff.get("name")));
        // Rendered in the member's (or the salon country's) language by the notification module.
        // queue() swallows its own failures and answers false, so a mail problem never rolls
        // back the team member: the row stays and the invite is marked FAILED for a resend.
        boolean queued;
        try {
            queued = messages.sendStaffInvite(email, String.valueOf(staff.get("name")), salon, businessId, link, ttlDays);
        } catch (RuntimeException e) {
            log.warn("Staff invite for staff id={} could not be queued: {}", staffId, e.toString());
            queued = false;
        }
        if (!queued) {
            jdbc.update("UPDATE staff_invites SET queued = FALSE WHERE token_hash = ?", sha256(token));
        }
        log.info("Staff invite for staff id={} business={} queued={}", staffId, businessId, queued);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("staffId", staffId);
        out.put("email", email);
        out.put("platform", platform);
        out.put("sent", queued);
        out.put("status", queued ? InviteStatus.SENT.name() : InviteStatus.FAILED.name());
        out.put("sentAt", LocalDateTime.now().toString());
        out.put("expiresAt", expires.toString());
        return out;
    }

    /** Puts the invitee on the Android tester list (closed test); a failure here never blocks the invite. */
    private void queueAndroidTester(String email, String name) {
        try {
            if (androidTesters != null) androidTesters.queueQuietly(email, name, "BUSINESS", "STAFF_INVITE");
        } catch (RuntimeException e) {
            log.warn("Android tester auto-queue failed for a staff invite: {}", e.toString());
        }
    }

    /** What the team list shows per member. NONE = never invited; FAILED = the email could not be queued. */
    public enum InviteStatus { NONE, SENT, ACCEPTED, EXPIRED, FAILED }

    public record InviteInfo(InviteStatus status, String sentAt, String expiresAt) {
        static final InviteInfo NONE = new InviteInfo(InviteStatus.NONE, null, null);
    }

    /**
     * Invite status for each staff id. A member with a sign-in (accepted invite, or the owner's
     * own linked profile) is ACCEPTED; otherwise the latest live invitation decides.
     */
    @Transactional(readOnly = true)
    public Map<Long, InviteInfo> statusFor(java.util.Collection<Long> staffIds) {
        Map<Long, InviteInfo> out = new java.util.HashMap<>();
        if (staffIds == null || staffIds.isEmpty()) return out;
        Object[] ids = staffIds.toArray();
        String marks = String.join(",", java.util.Collections.nCopies(ids.length, "?"));
        jdbc.query("SELECT s.id, s.user_id, i.created_at, i.expires_at, i.accepted_at, i.queued "
                + "FROM staff s LEFT JOIN LATERAL (SELECT created_at, expires_at, accepted_at, queued "
                + "  FROM staff_invites WHERE staff_id = s.id AND revoked_at IS NULL "
                + "  ORDER BY created_at DESC, id DESC LIMIT 1) i ON TRUE "
                + "WHERE s.id IN (" + marks + ")", (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                    long id = rs.getLong("id");
                    java.sql.Timestamp created = rs.getTimestamp("created_at");
                    java.sql.Timestamp exp = rs.getTimestamp("expires_at");
                    String sentAt = created == null ? null : created.toLocalDateTime().toString();
                    String expiresAt = exp == null ? null : exp.toLocalDateTime().toString();
                    InviteStatus st;
                    if (rs.getObject("user_id") != null || rs.getTimestamp("accepted_at") != null) {
                        st = InviteStatus.ACCEPTED;
                    } else if (created == null) {
                        st = InviteStatus.NONE;
                    } else if (!rs.getBoolean("queued")) {
                        st = InviteStatus.FAILED;
                    } else if (exp != null && exp.toLocalDateTime().isBefore(LocalDateTime.now())) {
                        st = InviteStatus.EXPIRED;
                    } else {
                        st = InviteStatus.SENT;
                    }
                    out.put(id, new InviteInfo(st, sentAt, expiresAt));
                }, ids);
        return out;
    }

    /** True when the staff row is tied to a sign-in (accepted invite or the owner's own profile). */
    @Transactional(readOnly = true)
    public boolean hasAccount(long staffId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ? AND user_id IS NOT NULL",
                Integer.class, staffId);
        return n != null && n > 0;
    }

    /**
     * Owner exemption for the sign-up wizard ("Just me"): the salon's first team member, added by
     * the owner without an email, is the owner's own profile. Returns the owner's sign-in email
     * so the row can be linked to it; empty in every other case (the email stays required).
     */
    @Transactional(readOnly = true)
    public java.util.Optional<String> ownerEmailForFirstSelfProfile(long businessId, Long callerUserId) {
        if (callerUserId == null) return java.util.Optional.empty();
        List<String> rows = jdbc.queryForList("SELECT u.email FROM businesses b JOIN users u ON u.id = b.owner_id "
                + "WHERE b.id = ? AND b.owner_id = ? "
                + "AND NOT EXISTS (SELECT 1 FROM staff s WHERE s.business_id = b.id AND s.is_active = TRUE)",
                String.class, businessId, callerUserId);
        return rows.isEmpty() || rows.get(0) == null ? java.util.Optional.empty() : java.util.Optional.of(rows.get(0));
    }

    /**
     * One email, one account: a team member cannot be added (or re-pointed) to an address that
     * already signs in to booqi. The salon owner's own address is exempt: that row is the
     * owner's own profile and is linked to their account, not invited. (Joining a second salon
     * with the same account is a later feature; until then the salon is told plainly.)
     */
    @Transactional(readOnly = true)
    public void requireNoExistingAccount(Long businessId, String email) {
        String address = com.booksy.platform.identity.IdentityNormalizer.email(email);
        if (address == null) return;
        StaffAccountApi.Account existing = accounts.find(address);
        if (existing == null) return;
        if (businessId != null) {
            Integer owns = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM businesses WHERE id = ? AND owner_id = ?", Integer.class, businessId, existing.id());
            if (owns != null && owns > 0) return;
        }
        throw new com.booksy.platform.web.CodedStatusException(HttpStatus.CONFLICT,
                "Bu e-poçt artıq qeydiyyatdadır: bu şəxsin artıq booqi hesabı var. Başqa e-poçt istifadə edin.",
                com.booksy.platform.identity.IdentityNormalizer.EMAIL_TAKEN);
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
            // MULTI-ROLE: a customer account may take a team seat with the same sign-in (it used to be a 409).
            // booqi's own back-office accounts stay separate.
            if ("ADMIN".equals(existing.role())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                        "This email belongs to a booqi administrator account. Ask the salon to invite you with a different email.");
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
        link(businessId, staffId, userId, sha256(token));
        return Map.of("email", email, "businessId", businessId);
    }

    /**
     * MULTI-ROLE: accept an invitation while already signed in. The invitation must be addressed to the signed-in
     * account's own email, so a forwarded link cannot be used to take the seat. Back-office accounts are refused.
     */
    @Transactional
    public MembershipApi.PendingInvite acceptSignedIn(long inviteId, long userId, String accountEmail) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT i.business_id, i.staff_id, i.email, i.expires_at, i.accepted_at, i.revoked_at, i.token_hash, "
                + "s.name AS staff_name, s.is_active, b.name AS salon_name "
                + "FROM staff_invites i JOIN staff s ON s.id = i.staff_id JOIN businesses b ON b.id = i.business_id "
                + "WHERE i.id = ?", inviteId);
        // One answer for "no such invite" and "someone else's invite": ids are guessable, the email is the key.
        if (rows.isEmpty() || accountEmail == null
                || !accountEmail.trim().equalsIgnoreCase(String.valueOf(rows.get(0).get("email")).trim())) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "This invitation is not valid");
        }
        Map<String, Object> inv = checkOpen(rows.get(0));
        StaffAccountApi.Account account = accounts.find(accountEmail);
        if (account == null || account.id() != userId || "ADMIN".equals(account.role())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This account cannot join a salon team");
        }
        long businessId = ((Number) inv.get("business_id")).longValue();
        link(businessId, ((Number) inv.get("staff_id")).longValue(), userId, String.valueOf(inv.get("token_hash")));
        return new MembershipApi.PendingInvite(inviteId, businessId, String.valueOf(inv.get("salon_name")));
    }

    private void link(long businessId, long staffId, long userId, String tokenHash) {
        Integer clash = jdbc.queryForObject(
                "SELECT COUNT(*) FROM staff WHERE business_id = ? AND user_id = ? AND id <> ?",
                Integer.class, businessId, userId, staffId);
        if (clash != null && clash > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This account is already on this salon's team");
        }
        jdbc.update("UPDATE staff SET user_id = ?, updated_at = NOW() WHERE id = ?", userId, staffId);
        jdbc.update("UPDATE staff_invites SET accepted_at = NOW() WHERE token_hash = ?", tokenHash);
        log.info("Staff invite accepted: staff id={} business={} user={}", staffId, businessId, userId);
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
        return checkOpen(rows.get(0));
    }

    private Map<String, Object> checkOpen(Map<String, Object> inv) {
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
                "SELECT s.id, s.business_id, s.name, s.email, s.user_id, s.platform, b.name AS salon_name "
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
