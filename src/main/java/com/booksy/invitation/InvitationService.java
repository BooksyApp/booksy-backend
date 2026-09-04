package com.booksy.invitation;

import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.web.IdempotencyGuard;
import com.booksy.platform.web.PageBounds;

/**
 * #72: SQL + authorization logic for {@code /api/invitations/**}, moved out of
 * {@link InvitationController}. Behaviour is unchanged — same queries, same
 * projection (#114), same ownership rules (#83 / #81).
 */
@Service
public class InvitationService {

    // #114: an explicit projection instead of SELECT * — a column added to the table
    // later (e.g. an internal note) is not silently exposed through the API.
    private static final String COLS =
        "id, business_id, client_email, client_name, referral_code, status, invited_by, " +
        "message, sent_at, accepted_at, expires_at, created_at";

    private final JdbcTemplate jdbc;
    private final IdempotencyGuard idempotency;   // #160

    public InvitationService(JdbcTemplate jdbc, IdempotencyGuard idempotency) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
    }

    public List<Map<String, Object>> listForBusiness(Long businessId, Integer limit, Integer offset) {
        PageBounds p = PageBounds.of(limit, offset);   // #157
        return jdbc.queryForList(
            "SELECT " + COLS + " FROM invitations WHERE business_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?",
            businessId, p.limit(), p.offset());
    }

    /**
     * The referral code is non-numeric, so the shared TenantAuthorizationFilter can't
     * resolve a businessId from the path and skips its ownership check — leaving this
     * lookup able to return any tenant's invitation PII (client_email/name) by code.
     * This is only used by the owner dashboard, so ownership is enforced here: the
     * caller must own the invitation's business (ADMIN and internal calls bypass).
     */
    public Map<String, Object> getByCode(String referralCode, String userId, String role) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT " + COLS + " FROM invitations WHERE referral_code = ?", referralCode);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        Map<String, Object> invitation = rows.get(0);
        authorizeBusinessAccess(invitation.get("business_id"), userId, role);
        return invitation;
    }

    /** Enforce that the caller owns {businessId}. Internal calls (no identity) and ADMINs bypass. */
    private void authorizeBusinessAccess(Object businessIdRaw, String userId, String role) {
        if (userId == null || userId.isBlank() || "ADMIN".equalsIgnoreCase(role)) return;
        Long businessId = toLong(businessIdRaw);
        if (businessId == null) return;
        long uid;
        try {
            uid = Long.parseLong(userId.trim());
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Bad user identity");
        }
        Long ownerId = jdbc.query("SELECT owner_id FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Long) rs.getObject(1, Long.class) : null, businessId);
        // Unknown business (owner null) → let it through rather than masking; a known
        // owner that isn't the caller → forbidden.
        if (ownerId != null && ownerId != uid) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access to this invitation is not allowed");
        }
    }

    public Map<String, Object> getById(Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT " + COLS + " FROM invitations WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        return rows.get(0);
    }

    public Map<String, Object> create(InvitationCreateRequest req, String userId, String idemKey) {
        var replay = idempotency.lookup("invitation", idemKey);   // #160
        if (replay.isPresent()) return getById(replay.get());

        String code = req.referralCode() != null
                ? req.referralCode()
                : UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        // #83: the inviting user is the authenticated caller, never a body field —
        // otherwise a caller could attribute invitations to anyone. Fall back to the
        // body value only for identity-less internal/admin tooling calls.
        Long invitedBy = (userId != null && !userId.isBlank()) ? toLong(userId) : req.invitedBy();
        Long id = jdbc.queryForObject(
            "INSERT INTO invitations (business_id, client_email, client_name, referral_code, status, invited_by, message, expires_at) " +
            "VALUES (?,?,?,?,'PENDING',?,?,?) RETURNING id",
            Long.class,
            req.businessId(),
            req.clientEmail(),
            req.clientName(),
            code,
            invitedBy,
            req.message(),
            req.expiresAt() != null ? Timestamp.valueOf(req.expiresAt()) : null
        );
        if (id != null) idempotency.record("invitation", idemKey, id);   // #160
        return getById(id);
    }

    public Map<String, Object> cancel(Long id) {
        int rows = jdbc.update("UPDATE invitations SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        return getById(id);
    }

    public Map<String, Object> markSent(Long id) {
        int rows = jdbc.update(
            "UPDATE invitations SET status = 'SENT', sent_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        return getById(id);
    }

    /**
     * #81: the invitee accepts — they do NOT own the business, so this cannot live
     * under the tenant-ownership-guarded /api/invitations/{id} path. Authz is by
     * invitee identity: the caller's JWT email must match the invitation's
     * client_email (platform ADMIN bypasses).
     */
    public Map<String, Object> accept(Long id, String callerEmail, String role) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLS + " FROM invitations WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        Map<String, Object> invitation = rows.get(0);

        boolean admin = "ADMIN".equalsIgnoreCase(role);
        if (!admin) {
            Object invitee = invitation.get("client_email");
            if (callerEmail == null || callerEmail.isBlank() || invitee == null
                    || !callerEmail.equalsIgnoreCase(invitee.toString())) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Only the invited person can accept this invitation");
            }
        }

        jdbc.update("UPDATE invitations SET status = 'ACCEPTED', accepted_at = NOW() WHERE id = ?", id);
        return getById(id);
    }

    public void delete(Long id) {
        // #114: 404 when nothing was deleted instead of a misleading 204.
        if (jdbc.update("DELETE FROM invitations WHERE id = ?", id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        }
    }

    private static Long toLong(Object v) {
        if (v == null) return null;
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return null; }
    }
}
