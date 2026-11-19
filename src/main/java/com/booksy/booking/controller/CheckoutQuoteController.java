package com.booksy.booking.controller;

import java.util.Map;
import java.util.Set;

import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.booking.service.BookingRefsImpl;
import com.booksy.booking.service.checkout.CheckoutQuoteService;
import com.booksy.platform.ids.api.InboundIds;
import com.booksy.platform.ids.api.PublicIds;

/**
 * POST /api/businesses/{businessId}/checkout/quote — the till's bill with everything the
 * salon already knows applied (packages, memberships, promo, deposit, prepayment, wallet),
 * plus the client's debt and a points suggestion. Read-only.
 *
 * Tenant-checked by the /api/businesses/{businessId} mapping; the till permission is in
 * TeamPermissions. The body takes public ids (client, appointments, services).
 */
@RestController
public class CheckoutQuoteController {

    private final CheckoutQuoteService quotes;
    private final PublicIds publicIds;
    private final org.springframework.jdbc.core.JdbcTemplate jdbc;

    public CheckoutQuoteController(CheckoutQuoteService quotes, PublicIds publicIds,
            org.springframework.jdbc.core.JdbcTemplate jdbc) {
        this.quotes = quotes;
        this.publicIds = publicIds;
        this.jdbc = jdbc;
    }

    @PostMapping("/api/businesses/{businessId}/checkout/quote")
    public Map<String, Object> quote(@PathVariable int businessId, @RequestBody Map<String, Object> raw) {
        Map<String, Object> body = new java.util.HashMap<>(
                InboundIds.normalize(publicIds, raw, Map.of(), Set.of("appointmentIds")));
        // Bookings arrive as their public UUID (or a number); resolved the same way the sale does.
        if (raw.get("appointmentIds") instanceof java.util.List<?> refs) {
            BookingRefsImpl resolver = new BookingRefsImpl(jdbc);
            java.util.List<Long> ids = new java.util.ArrayList<>();
            for (Object r : refs) {
                if (r != null && !r.toString().isBlank()) ids.add(resolver.resolve(r.toString()));
            }
            body.put("appointmentIds", ids);
        }
        return quotes.quote(businessId, body);
    }
}
