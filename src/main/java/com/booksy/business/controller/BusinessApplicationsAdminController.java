package com.booksy.business.controller;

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

import com.booksy.business.service.BusinessApprovalService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * Founder rule 2026-12-02: the back office's "Salon müraciətləri" queue. Reads for every admin level;
 * approve / reject for FULL admins (AdminAccess: OPERATOR and SUPPORT are read-only here).
 */
@RestController
@RequestMapping("/api/admin/business-applications")
@PreAuthorize("hasRole('ADMIN')")
public class BusinessApplicationsAdminController {

    private final BusinessApprovalService approvals;

    public BusinessApplicationsAdminController(BusinessApprovalService approvals) {
        this.approvals = approvals;
    }

    @IdsOut(value = PublicIdKind.BUSINESS, nested = @IdsOut.Nest(key = "items", kind = PublicIdKind.BUSINESS))
    @GetMapping
    public Map<String, Object> list(@RequestParam(required = false) String status,
                                    @RequestParam(required = false) String q,
                                    @RequestParam(defaultValue = "0") int page,
                                    @RequestParam(defaultValue = "20") int size) {
        return approvals.list(status, q, page, size);
    }

    @IdsOut(skip = true, value = PublicIdKind.BUSINESS)
    @GetMapping("/counts")
    public Map<String, Long> counts() {
        return approvals.counts();
    }

    @IdsOut(PublicIdKind.BUSINESS)
    @GetMapping("/{id}")
    public Map<String, Object> one(@PathVariable @IdOf(PublicIdKind.BUSINESS) long id) {
        return approvals.item(id);
    }

    @IdsOut(PublicIdKind.BUSINESS)
    @PostMapping("/{id}/approve")
    public Map<String, Object> approve(Authentication auth, HttpServletRequest http,
                                       @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                       @RequestBody(required = false) Map<String, Object> body) {
        Object note = body == null ? null : body.get("note");
        return approvals.approve(id, actor(auth), actorId(http), note == null ? null : String.valueOf(note));
    }

    @IdsOut(PublicIdKind.BUSINESS)
    @PostMapping("/{id}/reject")
    public Map<String, Object> reject(Authentication auth, HttpServletRequest http,
                                      @PathVariable @IdOf(PublicIdKind.BUSINESS) long id,
                                      @RequestBody(required = false) Map<String, Object> body) {
        Object reason = body == null ? null : body.get("reason");
        return approvals.reject(id, actor(auth), actorId(http), reason == null ? null : String.valueOf(reason));
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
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
