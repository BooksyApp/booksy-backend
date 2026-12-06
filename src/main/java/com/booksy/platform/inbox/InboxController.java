package com.booksy.platform.inbox;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.growth.assisted.AssistedSalonService;
import com.booksy.platform.inbox.InboxModels.ActionRequest;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
import com.booksy.platform.inbox.InboxModels.BulkDef;
import com.booksy.platform.inbox.InboxModels.BulkRequest;
import com.booksy.platform.inbox.InboxModels.BulkResult;
import com.booksy.platform.inbox.InboxModels.Detail;
import com.booksy.platform.inbox.InboxModels.Listing;
import com.booksy.platform.security.AdminAccessInterceptor;

/**
 * The unified back-office inbox ("Gələnlər"). Open to every admin level; which types a level sees and which buttons it
 * gets is decided per type from the old page's own access rule (AdminAccess), inside {@link InboxService}.
 */
@RestController("adminInboxController")
@RequestMapping("/api/admin/inbox")
@PreAuthorize("hasRole('ADMIN')")
public class InboxController {

    private final InboxService inbox;
    private final AdminAccessInterceptor access;
    private final AssistedSalonService assisted;

    public InboxController(InboxService inbox, AdminAccessInterceptor access, AssistedSalonService assisted) {
        this.inbox = inbox;
        this.access = access;
        this.assisted = assisted;
    }

    @GetMapping
    public Listing list(Authentication auth, @RequestParam(required = false) String type,
                        @RequestParam(required = false) String status, @RequestParam(required = false) String q,
                        @RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) String cursor,
                        @RequestParam(required = false) String filter) {
        return inbox.list(level(auth), type, status, q, limit, cursor, filter);
    }

    @GetMapping("/{type}/{sourceId}")
    public Detail detail(Authentication auth, @PathVariable String type, @PathVariable String sourceId) {
        return inbox.detail(level(auth), type, sourceId);
    }

    @PostMapping("/{type}/{sourceId}/actions")
    public ActionResult act(Authentication auth, HttpServletRequest http, @PathVariable String type, @PathVariable String sourceId,
                            @RequestBody ActionRequest body) {
        Actor actor = new Actor(auth == null || auth.getName() == null ? "unknown" : auth.getName(), actorId(http));
        return inbox.act(level(auth), actor, type, sourceId, body == null ? null : body.action(),
                body == null ? null : body.reason(), body == null ? null : body.note(), body == null ? null : body.params());
    }

    /** The bulk actions this admin's level may use, per type. */
    @GetMapping("/bulk-actions")
    public List<BulkDef> bulkActions(Authentication auth) {
        return inbox.bulkActions(level(auth));
    }

    /** Same action on up to 50 rows of one type; every row is acted and audited on its own, the result lists each. */
    @PostMapping("/bulk")
    public BulkResult bulk(Authentication auth, HttpServletRequest http, @RequestBody BulkRequest body) {
        Actor actor = new Actor(auth == null || auth.getName() == null ? "unknown" : auth.getName(), actorId(http));
        return inbox.bulk(level(auth), actor, body == null ? null : body.ids(), body == null ? null : body.action(),
                body == null ? null : body.reason());
    }

    /** "Dəvəti ləğv et": the recipient and the exact default text the owner would get (FULL admins, like revoke). */
    @GetMapping("/assisted/{id}/cancel-preview")
    public Map<String, Object> assistedCancelPreview(Authentication auth,
            @PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long id) {
        if (!InboxService.may(level(auth), "POST", "/assisted-salons/x/revoke")) throw forbidden();
        return assisted.cancelPreview(id);
    }

    public record AssistedCancelRequest(Boolean sendEmail, String message) {}

    /** Revoke the assisted invite (reversible: Geri al = resend) and optionally mail the owner once; audited. */
    @PostMapping("/assisted/{id}/cancel")
    public Map<String, Object> assistedCancel(Authentication auth, HttpServletRequest http,
            @PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long id,
            @RequestBody(required = false) AssistedCancelRequest body) {
        if (!InboxService.may(level(auth), "POST", "/assisted-salons/x/revoke")) throw forbidden();
        String email = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        boolean send = body != null && Boolean.TRUE.equals(body.sendEmail());
        Map<String, Object> r = assisted.cancel(id, send, body == null ? null : body.message(), email, actorId(http));
        inbox.audit(email, "ASSISTED", "cancel", String.valueOf(id), send ? "email=" + r.get("emailSent") : "email=off");
        return r;
    }

    /** Service packs the assisted-salon form offers (FULL admins, like the old page). */
    @GetMapping("/assisted/packs")
    public List<Map<String, Object>> assistedPacks(Authentication auth) {
        if (!InboxService.may(level(auth), "GET", "/assisted-salons/packs")) throw forbidden();
        return assisted.packs();
    }

    /** Köməkli qeydiyyat from the inbox: the same service call as the old form, audited as inbox.assisted.create. */
    @PostMapping("/assisted")
    public ActionResult createAssisted(Authentication auth, HttpServletRequest http, @RequestBody AssistedSalonService.CreateRequest body) {
        String lvl = level(auth);
        if (!InboxService.may(lvl, "POST", "/assisted-salons")) throw forbidden();
        String email = auth == null || auth.getName() == null ? "unknown" : auth.getName();
        Map<String, Object> r = assisted.create(body, email, actorId(http));
        inbox.audit(email, "ASSISTED", "create", String.valueOf(r.get("id")), body == null ? null : body.ownerEmail());
        boolean existing = Boolean.TRUE.equals(r.get("existingAccount"));
        return new ActionResult(true, existing
                ? "Salon yaradıldı və mövcud hesaba bağlandı; sahib öz hesabı ilə daxil olur."
                : "Salon yaradıldı, sahibə giriş linki e-poçtla göndərilir.");
    }

    private static org.springframework.web.server.ResponseStatusException forbidden() {
        return new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                "Your access level does not allow this action.");
    }

    private String level(Authentication auth) {
        return access.levelOf(auth == null ? null : auth.getName());
    }

    private static Long actorId(HttpServletRequest http) {
        try {
            String h = http.getHeader("X-User-Id");
            return h == null || h.isBlank() ? null : Long.valueOf(h.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
