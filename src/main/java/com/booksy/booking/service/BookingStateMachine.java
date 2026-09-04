package com.booksy.booking.service;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Set;

/**
 * #187: legal appointment status transitions. Before this, confirm / cancel / complete
 * flipped {@code appointments.status} with no check, so a CANCELLED booking could be
 * "confirmed" again and a COMPLETED one cancelled.
 *
 * <pre>
 *   PENDING   -> CONFIRMED | COMPLETED | CANCELLED
 *   CONFIRMED -> COMPLETED | CANCELLED
 *   COMPLETED -> (terminal)
 *   CANCELLED -> (terminal)
 * </pre>
 *
 * NO_SHOW is not modelled here — the {@code chk_appointment_status} DB constraint does
 * not permit it yet (see #270).
 */
public final class BookingStateMachine {

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "PENDING",   Set.of("CONFIRMED", "COMPLETED", "CANCELLED"),
            "CONFIRMED", Set.of("COMPLETED", "CANCELLED"),
            "COMPLETED", Set.of(),
            "CANCELLED", Set.of());

    private BookingStateMachine() {
    }

    /** Throw 409 if {@code from -> to} is not a permitted transition. Same-state is a no-op. */
    public static void assertCanTransition(String from, String to) {
        String f = from == null || from.isBlank() ? "PENDING" : from.toUpperCase();
        String t = to == null ? "" : to.toUpperCase();
        if (f.equals(t)) {
            return;
        }
        if (!ALLOWED.getOrDefault(f, Set.of()).contains(t)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Illegal booking status transition: " + f + " → " + t);
        }
    }
}
