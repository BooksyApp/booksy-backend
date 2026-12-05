package com.booksy.platform.inbox;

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

import com.booksy.platform.inbox.InboxModels.ActionRequest;
import com.booksy.platform.inbox.InboxModels.ActionResult;
import com.booksy.platform.inbox.InboxModels.Actor;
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

    public InboxController(InboxService inbox, AdminAccessInterceptor access) {
        this.inbox = inbox;
        this.access = access;
    }

    @GetMapping
    public Listing list(Authentication auth, @RequestParam(required = false) String type,
                        @RequestParam(required = false) String status, @RequestParam(required = false) String q,
                        @RequestParam(defaultValue = "50") int limit, @RequestParam(required = false) String cursor) {
        return inbox.list(level(auth), type, status, q, limit, cursor);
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
                body == null ? null : body.reason(), body == null ? null : body.note());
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
