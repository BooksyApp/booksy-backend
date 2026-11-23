package com.booksy.growth.lead;

import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The ops lead inbox. ADMIN only; FULL and OPERATOR write, SUPPORT reads (AdminAccess). */
@RestController
@RequestMapping("/api/admin/salon-leads")
@RequiredArgsConstructor
@PreAuthorize("hasRole('ADMIN')")
public class SalonLeadAdminController {

    private final SalonLeadService service;
    private final LeadConfirmationRenderer confirmation;

    public record UpdateRequest(String status, String adminNotes) {}

    public record ReplyRequest(String subject, String body) {}

    @GetMapping
    public SalonLeadService.Page list(@RequestParam(required = false) String status,
                                      @RequestParam(required = false) String q,
                                      @RequestParam(required = false) Integer page) {
        return service.list(status, q, page);
    }

    @PostMapping("/test-email")
    public Map<String, String> testEmail() {
        return Map.of("status", service.sendTestEmail());
    }

    @GetMapping("/new-count")
    public Map<String, Long> newCount() {
        return Map.of("count", service.countNew());
    }

    @GetMapping("/{id}")
    public SalonLead get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PatchMapping("/{id}")
    public SalonLead update(@PathVariable UUID id, @RequestBody Map<String, Object> body) {
        String status = body.get("status") instanceof String s ? s : null;
        boolean notesGiven = body.containsKey("adminNotes");
        String notes = body.get("adminNotes") instanceof String s ? s : null;
        return service.update(id, status, notes, notesGiven);
    }

    /** What the salon's confirmation email looks like for this lead (nothing is sent). */
    @GetMapping("/{id}/confirmation-preview")
    public LeadConfirmationRenderer.Rendered preview(@PathVariable UUID id) {
        return confirmation.render(service.get(id));
    }

    @PostMapping("/{id}/send-invite-reply")
    public Map<String, String> reply(@PathVariable UUID id, @RequestBody ReplyRequest body) {
        service.sendFollowUp(id, body.subject(), body.body());
        return Map.of("status", "QUEUED");
    }
}
