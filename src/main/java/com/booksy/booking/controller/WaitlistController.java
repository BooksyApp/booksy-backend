package com.booksy.booking.controller;

import java.util.List;

import jakarta.validation.Valid;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.dto.WaitlistRequest;
import com.booksy.booking.model.WaitlistEntry;
import com.booksy.booking.service.WaitlistService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/** #279: customer-facing waitlist — join, list own entries, leave. */
@RestController
@RequestMapping("/api/customer/waitlist")
public class WaitlistController {

    private final WaitlistService service;

    public WaitlistController(WaitlistService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<WaitlistEntry> join(Authentication auth, @Valid @RequestBody WaitlistRequest req) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.status(HttpStatus.CREATED).body(service.join(auth.getName(), req));
    }

    @GetMapping
    public ResponseEntity<List<java.util.Map<String, Object>>> listMine(Authentication auth) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(service.listForCustomerDetailed(auth.getName()));
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> leave(Authentication auth, @PathVariable @IdOf(PublicIdKind.WAITLIST_ENTRY) Long id) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        service.cancel(id, auth.getName());
        return ResponseEntity.noContent().build();
    }
}
