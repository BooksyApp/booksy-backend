package com.booksy.invitation;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Thin HTTP layer for {@code /api/invitations/**}. All SQL and authorization live
 * in {@link InvitationService} (#72).
 */
@RestController
@RequestMapping("/api/invitations")
@IdsOut(PublicIdKind.INVITATION)
public class InvitationController {

    private final InvitationService invitations;

    public InvitationController(InvitationService invitations) {
        this.invitations = invitations;
    }

    /** GET /api/invitations/business/{businessId} */
    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> getByBusiness(@PathVariable Long businessId,
                                                  @RequestParam(required = false) Integer limit,
                                                  @RequestParam(required = false) Integer offset) {
        return invitations.listForBusiness(businessId, limit, offset);
    }

    /** GET /api/invitations/code/{referralCode} */
    @GetMapping("/code/{referralCode}")
    public Map<String, Object> getByCode(
            @PathVariable String referralCode,
            @RequestHeader(value = "X-User-Id", required = false) String userId,
            @RequestHeader(value = "X-User-Role", required = false) String role) {
        return invitations.getByCode(referralCode, userId, role);
    }

    /** GET /api/invitations/{id} */
    @GetMapping("/{id}")
    public Map<String, Object> getById(@PathVariable @IdOf(PublicIdKind.INVITATION) Long id) {
        return invitations.getById(id);
    }

    /** POST /api/invitations */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@jakarta.validation.Valid @RequestBody InvitationCreateRequest body,
                                      @RequestHeader(value = "X-User-Id", required = false) String userId,
                                      @RequestHeader(value = "Idempotency-Key", required = false) String idemKey) {
        return invitations.create(body, userId, idemKey);
    }

    /** PUT /api/invitations/{id}/cancel */
    @PutMapping("/{id}/cancel")
    public Map<String, Object> cancel(@PathVariable @IdOf(PublicIdKind.INVITATION) Long id) {
        return invitations.cancel(id);
    }

    /** PUT /api/invitations/{id}/sent */
    @PutMapping("/{id}/sent")
    public Map<String, Object> markSent(@PathVariable @IdOf(PublicIdKind.INVITATION) Long id) {
        return invitations.markSent(id);
    }

    /** PUT /api/invitations/accept/{id} */
    @PutMapping("/accept/{id}")
    public Map<String, Object> accept(@PathVariable @IdOf(PublicIdKind.INVITATION) Long id,
                                      Authentication auth,
                                      @RequestHeader(value = "X-User-Role", required = false) String role) {
        return invitations.accept(id, auth != null ? auth.getName() : null, role);
    }

    /** DELETE /api/invitations/{id} */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable @IdOf(PublicIdKind.INVITATION) Long id) {
        invitations.delete(id);
    }
}
