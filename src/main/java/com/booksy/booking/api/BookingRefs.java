package com.booksy.booking.api;

import java.util.Collection;
import java.util.Map;
import java.util.UUID;

/**
 * Public booking references. Bookings cross the API as appointments.public_id (a UUID,
 * V119); the sequential numeric id stays internal. Other modules translate through this.
 */
public interface BookingRefs {

    /** Internal id for a public UUID; 404 "Booking not found" for anything else. */
    long resolve(String ref);

    /** As {@link #resolve} but null for a null/blank reference. */
    Long resolveOrNull(String ref);

    UUID publicIdOf(long id);

    Map<Long, UUID> publicIdsOf(Collection<Long> ids);
}
