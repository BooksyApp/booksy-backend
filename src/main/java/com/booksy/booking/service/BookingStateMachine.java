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
 *   PENDING   -> CONFIRMED | COMPLETED | CANCELLED | NO_SHOW
 *   CONFIRMED -> COMPLETED | CANCELLED | NO_SHOW
 *   COMPLETED -> (terminal)
 *   CANCELLED -> (terminal)
 *   NO_SHOW   -> (terminal)
 * </pre>
 *
 * #270: NO_SHOW is now a real terminal state (see V22 / {@code chk_appointment_status}).
 */
public final class BookingStateMachine {

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "PENDING",   Set.of("CONFIRMED", "COMPLETED", "CANCELLED", "NO_SHOW"),
            "CONFIRMED", Set.of("COMPLETED", "CANCELLED", "NO_SHOW"),
            "COMPLETED", Set.of(),
            "CANCELLED", Set.of(),
            "NO_SHOW",   Set.of());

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
