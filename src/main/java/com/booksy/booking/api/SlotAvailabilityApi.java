package com.booksy.booking.api;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * Availability questions other modules (the public salon directory) ask, answered with
 * the booking module's own slot calculation so the two can never disagree.
 */
public interface SlotAvailabilityApi {

    /**
     * True when at least one of {@code serviceIds} has a free start time on {@code date}
     * (any staff member) inside [{@code from}, {@code to}). Null bounds are open. Bounded
     * work: only the first few services are probed.
     */
    boolean hasFreeSlot(long businessId, List<Long> serviceIds, LocalDate date, LocalTime from, LocalTime to);

    /**
     * The earliest free start (salon-local wall clock) for this staff member in the next
     * {@code daysAhead} days, for any of {@code serviceIds}; null when there is none.
     */
    LocalDateTime nextFree(long businessId, long staffId, List<Long> serviceIds, int daysAhead);

    /**
     * The next {@code count} free start times (salon-local wall clock, ascending, distinct) across
     * {@code serviceIds} and any staff member within {@code daysAhead} days. Empty when none.
     */
    List<LocalDateTime> nextSlots(long businessId, List<Long> serviceIds, int count, int daysAhead);

    /**
     * The salon's availability version (V134): changes whenever anything that decides its
     * free times changes. Callers caching derived answers put it in their key.
     */
    long availabilityVersion(long businessId);
}
