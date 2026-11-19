package com.booksy.notification.controller;

import java.util.List;
import java.util.Map;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.notification.service.NotificationTemplateAdminService;

/** Booking-email wording editor. Admin app only (the /api/admin/** route group). */
@RestController
@RequestMapping("/api/admin/notification-templates")
@PreAuthorize("hasRole('ADMIN')")
public class NotificationTemplateAdminController {

    private final NotificationTemplateAdminService templates;

    public NotificationTemplateAdminController(NotificationTemplateAdminService templates) {
        this.templates = templates;
    }

    @GetMapping
    public List<Map<String, Object>> list() {
        return templates.list();
    }

    @PostMapping("/preview")
    public Map<String, Object> preview(@RequestBody Map<String, String> body) {
        return templates.preview(body.get("key"), body.get("text"));
    }

    @PutMapping
    public ResponseEntity<Void> save(Authentication auth, @RequestBody Map<String, String> body) {
        templates.save(actor(auth), body.get("key"), body.get("locale"), body.get("text"));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping
    public ResponseEntity<Void> reset(Authentication auth, @RequestParam String key, @RequestParam String locale) {
        templates.reset(actor(auth), key, locale);
        return ResponseEntity.noContent().build();
    }

    private static String actor(Authentication auth) {
        return auth == null || auth.getName() == null ? "unknown" : auth.getName();
    }
}
