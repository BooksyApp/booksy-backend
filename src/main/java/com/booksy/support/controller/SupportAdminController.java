package com.booksy.support.controller;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.support.dto.AdminReplyRequest;
import com.booksy.support.dto.AdminTicketList;
import com.booksy.support.dto.AdminTicketThread;
import com.booksy.support.dto.AdminUpdateRequest;
import com.booksy.support.service.SupportAdminService;

/** The ops inbox. ADMIN only, twice: SecurityConfig gates /api/admin/** and every method repeats it. */
@RestController
@RequestMapping("/api/admin/support")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class SupportAdminController {

    private final SupportAdminService service;

    @GetMapping("/tickets")
    public AdminTicketList list(@RequestParam(required = false) String status,
                                @RequestParam(required = false) String category,
                                @RequestParam(required = false) String requesterType,
                                @RequestParam(required = false) String priority,
                                @RequestParam(required = false) String assignee,
                                @RequestParam(required = false) String q,
                                @RequestParam(required = false) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) Long businessId) {
        return service.list(status, category, requesterType, priority, assignee, q, businessId);
    }

    @GetMapping("/tickets/{ref}")
    public AdminTicketThread detail(@PathVariable String ref) {
        return service.detail(ref);
    }

    @PostMapping("/tickets/{ref}/replies")
    public AdminTicketThread reply(Authentication auth, @PathVariable String ref, @RequestBody AdminReplyRequest body) {
        return service.reply(actor(auth), ref, body.body(), body.internal(), body.status());
    }

    @PutMapping("/tickets/{ref}")
    public AdminTicketThread update(Authentication auth, @PathVariable String ref, @RequestBody AdminUpdateRequest body) {
        return service.update(actor(auth), ref, body.status(), body.priority(), body.assignee());
    }

    /** needingAnswer (kept), open, and first-reply minutes / SLA breaches of tickets created in the window. */
    @GetMapping("/summary")
    public java.util.Map<String, Object> summary(@RequestParam(required = false) Integer range,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(defaultValue = "false") boolean includeTest) {
        return service.summary(range, from, to, includeTest);
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
