package com.booksy.booking.ai;

import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Chat and confirm: customer web only (/api/customer, web tokens). Availability is a public GET (under salons) so the
 * widget can hide itself; chat and confirm need the signed-in customer.
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)
@RestController
public class AiReceptionistController {

    private final AiReceptionistService service;

    public AiReceptionistController(AiReceptionistService service) {
        this.service = service;
    }

    public record ChatRequest(List<Map<String, String>> messages) {}

    public record ConfirmRequest(String token) {}

    @GetMapping("/api/public/salons/{businessId}/ai-receptionist")
    public Map<String, Object> status(@PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long businessId) {
        return Map.of("available", service.available(businessId));
    }

    @PostMapping("/api/customer/businesses/{businessId}/ai-receptionist/chat")
    public ResponseEntity<Map<String, Object>> chat(Authentication auth, @PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long businessId, @RequestBody ChatRequest body) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        var r = service.chat(auth.getName(), businessId, body.messages());
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("reply", r.reply());
        out.put("proposal", r.proposal());
        out.put("handoff", r.handoff());
        return ResponseEntity.ok(out);
    }

    @PostMapping("/api/customer/businesses/{businessId}/ai-receptionist/confirm")
    public ResponseEntity<Map<String, Object>> confirm(Authentication auth, @PathVariable @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.BUSINESS) long businessId, @RequestBody ConfirmRequest body) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(service.confirm(auth.getName(), businessId, body.token()));
    }
}
