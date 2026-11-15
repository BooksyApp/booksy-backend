package com.booksy.booking.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.BookingConflict;

/**
 * Decides what a salon-side booking write does with the conflicts it found. Used ONLY by
 * the salon controller ({@code /api/bookings}); the customer/public booking path must
 * never depend on this class (ModuleBoundaries-style ArchUnit test enforces it).
 */
@Component
public class BookingOverridePolicy {

    /** What the caller asked for in the request body's {@code override} object. */
    public record OverrideRequest(Boolean confirm, String reason) {
        public boolean confirmed() { return Boolean.TRUE.equals(confirm); }
    }

    public enum Outcome { CLEAN, OVERRIDDEN }

    /**
     * No conflicts: CLEAN. Conflicts and a confirmed override from a caller who holds the
     * permission: OVERRIDDEN. Conflicts and no confirm: 409 with the list (canOverride says
     * whether the caller could confirm). Confirm without the permission: 403.
     */
    public Outcome decide(List<BookingConflict> conflicts, OverrideRequest override, boolean permitted) {
        if (conflicts.isEmpty()) return Outcome.CLEAN;
        if (override != null && override.confirmed()) {
            if (!permitted) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                        "Your role does not include overriding booking conflicts");
            }
            return Outcome.OVERRIDDEN;
        }
        throw new BookingConflictException(conflicts, permitted);
    }

    /** Reason trimmed to the column size, null when blank. */
    public static String cleanReason(OverrideRequest override) {
        if (override == null || override.reason() == null || override.reason().isBlank()) return null;
        String r = override.reason().trim();
        return r.substring(0, Math.min(r.length(), 500));
    }
}
