package com.booksy.booking.api;

/**
 * What booqi ops (the platform back office) may do to a booking through the booking module.
 *
 * A-04: an admin cancellation used to be a bare status UPDATE, so the customer and the salon
 * learned nothing. Going through here gives it the same side effects as the salon's own
 * cancellation: the live calendar update, the customer's email, the salon's alert and the
 * waitlist wake-up.
 */
public interface PlatformBookingApi {

    /**
     * Cancel the booking on booqi's behalf. Records {@code cancelled_by = 'PLATFORM'} and the
     * reason (shown to the customer and the salon); notifications go out after the commit.
     *
     * @return false when there is no such booking
     */
    boolean cancelByPlatform(long bookingId, String reason);
}
