package com.booksy.invitation;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.sql.Timestamp;
import java.util.*;

@RestController
@RequestMapping("/api/invitations")
public class InvitationController {

    private final JdbcTemplate jdbc;

    // #114: an explicit projection instead of SELECT * — a column added to the table
    // later (e.g. an internal note) is not silently exposed through the API.
    private static final String COLS =
        "id, business_id, client_email, client_name, referral_code, status, invited_by, " +
        "message, sent_at, accepted_at, expires_at, created_at";

    private final com.booksy.platform.web.IdempotencyGuard idempotency;   // #160

    public InvitationController(JdbcTemplate jdbc, com.booksy.platform.web.IdempotencyGuard idempotency) {
        this.jdbc = jdbc;
        this.idempotency = idempotency;
    }

    /** GET /api/invitations/business/{businessId} */
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> getByBusiness(@PathVariable Long businessId,
                                                  @RequestParam(required = false) Integer limit,
                                                  @RequestParam(required = false) Integer offset) {
        var p = com.booksy.platform.web.PageBounds.of(limit, offset);   // #157
        return jdbc.queryForList(
            "SELECT " + COLS + " FROM invitations WHERE business_id = ? ORDER BY created_at DESC LIMIT ? OFFSET ?",
            businessId, p.limit(), p.offset());
    }

    /**
     * GET /api/invitations/code/{referralCode}
     *
     * The referral code is non-numeric, so the shared TenantAuthorizationFilter can't
     * resolve a businessId from the path and skips its ownership check — leaving this
     * endpoint able to return any tenant's invitation PII (client_email/name) by code.
     * This endpoint is only used by the owner dashboard, so we enforce ownership here:
     * the caller must own the invitation's business (ADMIN and internal calls bypass,
     * matching the filter's conventions).
     */
    @GetMapping("/code/{referralCode}")
    public Map<String, Object> getByCode(
            @PathVariable String referralCode,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String role) {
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

    /** GET /api/invitations/{id} */
    @GetMapping("/{id}")
    public Map<String, Object> getById(@PathVariable Long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT " + COLS + " FROM invitations WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        return rows.get(0);
    }

    /** POST /api/invitations */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody Map<String, Object> body,
                                      @RequestHeader(value = "X-User-Id", required = false) String userId,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey) {
        var replay = idempotency.lookup("invitation", idemKey);   // #160
        if (replay.isPresent()) return getById(replay.get());

        String code = body.getOrDefault("referralCode", UUID.randomUUID().toString().substring(0, 8).toUpperCase()).toString();
        // #83: the inviting user is the authenticated caller, never a body field —
        // otherwise a caller could attribute invitations to anyone. Fall back to the
        // body value only for identity-less internal/admin tooling calls.
        Long invitedBy = (userId != null && !userId.isBlank()) ? toLong(userId) : toLong(body.get("invitedBy"));
        Long id = jdbc.queryForObject(
            "INSERT INTO invitations (business_id, client_email, client_name, referral_code, status, invited_by, message, expires_at) " +
            "VALUES (?,?,?,?,'PENDING',?,?,?) RETURNING id",
            Long.class,
            toLong(body.get("businessId")),
            body.get("clientEmail"),
            body.get("clientName"),
            code,
            invitedBy,
            body.get("message"),
            body.get("expiresAt") != null ? Timestamp.valueOf(body.get("expiresAt").toString()) : null
        );
        if (id != null) idempotency.record("invitation", idemKey, id);   // #160
        return getById(id);
    }

    /** PUT /api/invitations/{id}/cancel */
    @PutMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable Long id) {
        int rows = jdbc.update("UPDATE invitations SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        return getById(id);
    }

    /** PUT /api/invitations/{id}/sent */
    @PutMapping("/{id}/sent")
    public Map<String, Object> markSent(@PathVariable Long id) {
        int rows = jdbc.update(
            "UPDATE invitations SET status = 'SENT', sent_at = NOW() WHERE id = ?", id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        return getById(id);
    }

    /**
     * PUT /api/invitations/accept/{id}
     *
     * #81: the invitee accepts — they do NOT own the business, so this cannot live
     * under the tenant-ownership-guarded /api/invitations/{id} path (which 403'd
     * every legitimate acceptance). The path puts a non-numeric segment first so
     * TenantAuthorizationFilter resolves no businessId and passes it through; authz
     * is by invitee identity here instead: the caller's JWT email must match the
     * invitation's client_email (platform ADMIN bypasses).
     */
    @PutMapping("/accept/{id}")
    public Map<String, Object> accept(@PathVariable Long id,
                                      Authentication auth,
                                      @RequestHeader(value = "X-User-Role", required = false) String role) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT " + COLS + " FROM invitations WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        Map<String, Object> invitation = rows.get(0);

        boolean admin = "ADMIN".equalsIgnoreCase(role);
        if (!admin) {
            String callerEmail = auth != null ? auth.getName() : null;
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

    /** DELETE /api/invitations/{id} */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable Long id) {
        // #114: 404 when nothing was deleted instead of a misleading 204.
        if (jdbc.update("DELETE FROM invitations WHERE id = ?", id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Invitation not found");
        }
    }

    private Long toLong(Object v) {
        if (v == null) return null;
        try { return Long.parseLong(v.toString()); } catch (Exception e) { return null; }
    }
}
