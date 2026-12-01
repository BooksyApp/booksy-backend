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

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }


    private final WaitlistService service;
    private final com.booksy.booking.service.CustomerBookingService customerBookings;

    public WaitlistController(WaitlistService service,
                              com.booksy.booking.service.CustomerBookingService customerBookings) {
        this.service = service;
        this.customerBookings = customerBookings;
    }

    /** The offer behind a claim link: salon, service, the held time and when the hold ends. */
    @GetMapping("/{id}/offer")
    public ResponseEntity<java.util.Map<String, Object>> offer(
            Authentication auth, @PathVariable @IdOf(PublicIdKind.WAITLIST_ENTRY) Long id) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        return ResponseEntity.ok(service.offerDetails(id, auth.getName()));
    }

    /** One click: books the held slot for the customer (410 when the hold has run out). */
    @PostMapping("/{id}/claim")
    public ResponseEntity<java.util.Map<String, Object>> claim(
            Authentication auth, @PathVariable @IdOf(PublicIdKind.WAITLIST_ENTRY) Long id) {
        if (auth == null) return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        WaitlistEntry entry = service.ownedByCustomer(id, auth.getName());
        java.util.Map<String, Object> booking = customerBookings.create(auth.getName(), service.claimRequest(entry));
        service.announceBooked(entry.getBusinessId());
        return ResponseEntity.status(HttpStatus.CREATED).body(booking);
    }

    @PostMapping
    public ResponseEntity<WaitlistEntry> join(Authentication auth, @Valid @RequestBody WaitlistRequest req) {
        requireFeature("waitlist", req.businessId());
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
