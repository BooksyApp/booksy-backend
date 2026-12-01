package com.booksy.booking.controller;

import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.dto.CartBookingCreateRequest;
import com.booksy.booking.dto.CustomerBookingCreateRequest;
import com.booksy.booking.dto.CustomerBookingRescheduleRequest;
import com.booksy.booking.dto.RecurringBookingCreateRequest;
import com.booksy.booking.service.CustomerBookingService;

/**
 * Endpoints for the customer mobile app.
 * All routes under /api/customer/** require a valid CUSTOMER JWT.
 *
 * #72: the HTTP mapping only — the JWT check and the ResponseEntity shaping. All
 * booking logic lives in {@link CustomerBookingService}.
 */
@com.booksy.platform.ids.api.IdsOut(com.booksy.platform.ids.api.PublicIdKind.APPOINTMENT)
@RestController
@RequestMapping("/api/customer")
@RequiredArgsConstructor
public class CustomerBookingController {

    /** Admin switches (feature_flags) and the online-payment switch: closed = 403, shown as "Tezliklə". */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.FeatureGate features;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.booksy.platform.features.OnlinePaymentsGate onlinePayments;

    private void requireFeature(String key, Long businessId) {
        if (features != null) features.require(key, businessId);
    }

    private void requireOnlinePayments() {
        if (onlinePayments == null || !onlinePayments.isLive()) {
            throw com.booksy.platform.features.OnlinePaymentsGate.disabled();
        }
    }

    private final CustomerBookingService customerBookings;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    @org.springframework.beans.factory.annotation.Value("${app.online-payments.enabled:false}")
    private boolean onlinePaymentsEnabled;

    /** GET /api/customer/bookings — all bookings for the authenticated customer. */
    @GetMapping("/bookings")
    public ResponseEntity<List<Map<String, Object>>> getMyBookings(Authentication auth) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.listForCustomer(auth.getName()));
    }

    /** POST /api/customer/bookings — create a booking; clientEmail is taken from the JWT. */
    @PostMapping("/bookings")
    public ResponseEntity<Map<String, Object>> createMyBooking(
            Authentication auth, @Valid @RequestBody CustomerBookingCreateRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(customerBookings.create(auth.getName(), body));
    }

    /**
     * #281: POST /api/customer/bookings/cart — book several DIFFERENT services
     * back-to-back in one visit. All-or-nothing: if any item can't be scheduled, the
     * whole visit is rolled back and the response names which item and why.
     */
    @PostMapping("/bookings/cart")
    public ResponseEntity<Map<String, Object>> createMyCartBooking(
            Authentication auth, @Valid @RequestBody CartBookingCreateRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(customerBookings.createCart(auth.getName(), body));
    }

    /** Move a whole multi-service visit to a new start; the chain is planned again. */
    @PostMapping("/bookings/visit/{visitId}/reschedule")
    public ResponseEntity<Map<String, Object>> rescheduleMyVisit(
            Authentication auth, @PathVariable java.util.UUID visitId,
            @Valid @RequestBody com.booksy.booking.dto.BasketRequests.Move body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.rescheduleVisit(auth.getName(), null, visitId,
                body.appointmentDate(), body.startTime()));
    }

    /** POST /api/customer/bookings/basket: several services, a master (or "any") each, one visit, all or nothing. */
    @PostMapping("/bookings/basket")
    public ResponseEntity<Map<String, Object>> createMyBasketBooking(
            Authentication auth, @Valid @RequestBody com.booksy.booking.dto.BasketRequests.Book body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(customerBookings.createBasket(auth.getName(), body));
    }

    /**
     * FG-W3-01: POST /api/customer/bookings/package — book a package service (several specialists
     * in one visit, optionally for a party). The server plans who does which step; all-or-nothing.
     */
    @PostMapping("/bookings/package")
    public ResponseEntity<Map<String, Object>> createMyPackageBooking(
            Authentication auth, @Valid @RequestBody com.booksy.booking.dto.PackageBookingCreateRequest body) {
        if (body.partySize() != null && body.partySize() > 1) requireFeature("group_booking", body.businessId());
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(customerBookings.createPackage(auth.getName(), body));
    }

    /**
     * #278: POST /api/customer/bookings/recurring — book a WEEKLY/BIWEEKLY series
     * (12 occurrences, v1 scope). An occurrence whose slot is unavailable is skipped
     * (reported in the response), not a request-wide failure.
     */
    @PostMapping("/bookings/recurring")
    public ResponseEntity<Map<String, Object>> createMyRecurringBooking(
            Authentication auth, @Valid @RequestBody RecurringBookingCreateRequest body) {
        requireFeature("recurring", body.businessId());
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(customerBookings.createRecurring(auth.getName(), body));
    }

    /**
     * #278: POST /api/customer/bookings/series/{seriesId}/cancel — cancel every
     * not-yet-happened, not-yet-cancelled occurrence of a recurring series belonging
     * to the caller. Already-happened occurrences are left alone.
     */
    @PostMapping("/bookings/series/{seriesId}/cancel")
    public ResponseEntity<Map<String, Object>> cancelMySeries(
            Authentication auth, @PathVariable java.util.UUID seriesId) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.cancelSeries(auth.getName(), seriesId));
    }

    /**
     * #4: POST /api/customer/bookings/{id}/deposit-checkout — a fresh Stripe session for a
     * deposit still owed. The one made at booking time was returned once and nowhere else,
     * so a customer who dismissed it had no way back and the booking was auto-cancelled
     * for non-payment with no way to prevent it.
     */
    @PostMapping("/bookings/{id}/deposit-checkout")
    public ResponseEntity<Map<String, Object>> depositCheckout(Authentication auth, @PathVariable String id) {
        requireOnlinePayments();
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.depositCheckout(auth.getName(), bookingRefs.resolve(id)));
    }

    /**
     * POST /api/customer/bookings/pay-online — Stripe Checkout for the full price of the
     * given bookings (one visit = several). 503 when online payments are not enabled.
     */
    @PostMapping("/bookings/pay-online")
    public ResponseEntity<Map<String, Object>> payOnline(
            Authentication auth, @RequestBody PayOnlineRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        // First release: no online payment at all, whatever the Stripe settings say.
        if (!onlinePaymentsEnabled) {
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
                    .body(Map.of("detail", "Online payment is not available yet. Please pay at the salon."));
        }
        if (body == null || body.bookingIds() == null || body.bookingIds().isEmpty()
                || body.bookingIds().size() > 10) {
            return ResponseEntity.badRequest().build();
        }
        List<Long> ids = body.bookingIds().stream().map(bookingRefs::resolve).toList();
        return ResponseEntity.ok(customerBookings.payOnline(auth.getName(), ids, body.successUrl(), body.cancelUrl()));
    }

    public record PayOnlineRequest(List<String> bookingIds, String successUrl, String cancelUrl) {}

    /**
     * POST /api/customer/bookings/{id}/cancel — cancel the caller's own booking.
     *
     * The body is optional and carries why. A salon could see that somebody had cancelled
     * and never why, which is the half that tells them anything.
     */
    @PostMapping("/bookings/{id}/cancel")
    public ResponseEntity<Map<String, Object>> cancelMyBooking(
            Authentication auth, @PathVariable String id,
            @RequestBody(required = false) CancelRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.cancel(auth.getName(), bookingRefs.resolve(id),
                body != null ? body.reason() : null, body != null ? body.noteOrReason() : null));
    }

    /** M-11: POST /api/customer/bookings/visit/{visitId}/cancel: the whole visit at once. Body optional: {reason}. */
    @PostMapping("/bookings/visit/{visitId}/cancel")
    public ResponseEntity<Map<String, Object>> cancelMyVisit(
            Authentication auth, @PathVariable java.util.UUID visitId,
            @RequestBody(required = false) CancelRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.cancelVisit(auth.getName(), visitId,
                body != null ? body.reason() : null, body != null ? body.noteOrReason() : null));
    }

    /** POST /api/customer/bookings/{id}/late {minutes} — "running late": tells the salon and stores the note. */
    @PostMapping("/bookings/{id}/late")
    public ResponseEntity<Map<String, Object>> runningLate(
            Authentication auth, @PathVariable String id, @RequestBody LateRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        if (body == null || body.minutes() == null) {
            throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST, "minutes is required");
        }
        return ResponseEntity.ok(customerBookings.markLate(auth.getName(), bookingRefs.resolve(id), body.minutes()));
    }

    /** GET /api/customer/bookings/{id}/eta?lat=&lng= — minutes until start and, with a position, travel time and leave-by. */
    @org.springframework.web.bind.annotation.GetMapping("/bookings/{id}/eta")
    public ResponseEntity<Map<String, Object>> eta(Authentication auth, @PathVariable String id,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Double lat,
            @org.springframework.web.bind.annotation.RequestParam(required = false) Double lng) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.eta(auth.getName(), bookingRefs.resolve(id), lat, lng));
    }

    public record LateRequest(Integer minutes) {}

    /** PUT /api/customer/bookings/{id} — reschedule the caller's own booking. */
    @PutMapping("/bookings/{id}")
    public ResponseEntity<Map<String, Object>> rescheduleMyBooking(
            Authentication auth, @PathVariable String id, @Valid @RequestBody CustomerBookingRescheduleRequest body) {
        if (auth == null) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        return ResponseEntity.ok(customerBookings.reschedule(auth.getName(), bookingRefs.resolve(id), body));
    }

    /** Both optional: a customer who does not want to say why still gets to cancel. */
    public record CancelRequest(String reason, String note) {
        /** The salon reads the note, so a bare reason is shown there too. */
        String noteOrReason() {
            return note != null && !note.isBlank() ? note : reason;
        }
    }
}
