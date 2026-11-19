package com.booksy.booking.controller;

import java.util.Map;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.api.BookingRefs;
import com.booksy.booking.service.PaymentLinkService;

/**
 * FG-W6-04. Hub side: {@code POST /api/payments/link/{bookingId}} makes the salon's link for one
 * of its own bookings (tenant-scoped by the {@code /api/payments/link} mapping). Customer side:
 * {@code /api/public/pay/{id}} is open to anyone holding the unguessable link, reads what to show
 * and starts a Stripe Checkout; it can change nothing else.
 */
@RestController
@RequiredArgsConstructor
public class PaymentLinkController {

    private final PaymentLinkService links;
    private final BookingRefs bookingRefs;

    @PostMapping("/api/payments/link/{bookingId}")
    public Map<String, Object> create(@PathVariable("bookingId") String bookingRef) {
        return links.createForBooking(bookingRefs.resolve(bookingRef));
    }

    @GetMapping("/api/public/pay/{id}")
    public Map<String, Object> describe(@PathVariable UUID id) {
        return links.describe(id);
    }

    @PostMapping("/api/public/pay/{id}/checkout")
    public Map<String, String> checkout(@PathVariable UUID id) {
        return links.checkout(id);
    }
}
