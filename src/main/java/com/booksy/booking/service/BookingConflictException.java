package com.booksy.booking.service;

import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.BookingConflict;

/**
 * A salon-side booking write hit one or more schedule conflicts. Mapped to a 409 with the
 * structured list; {@code canOverride} tells the hub whether this caller may confirm and
 * save anyway.
 */
public class BookingConflictException extends ResponseStatusException {

    private final List<BookingConflict> conflicts;
    private final boolean canOverride;

    public BookingConflictException(List<BookingConflict> conflicts, boolean canOverride) {
        super(HttpStatus.CONFLICT, conflicts.stream().map(BookingConflict::detail)
                .reduce((a, b) -> a + "; " + b).orElse("Booking conflicts"));
        this.conflicts = List.copyOf(conflicts);
        this.canOverride = canOverride;
    }

    public List<BookingConflict> conflicts() { return conflicts; }

    public boolean canOverride() { return canOverride; }
}
