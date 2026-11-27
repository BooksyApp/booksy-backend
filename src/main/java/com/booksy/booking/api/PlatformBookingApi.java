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

    /**
     * The salon closed itself (its owner deleted the account): every still-open booking that
     * has not started yet (PENDING or CONFIRMED, after "now" on the salon's clock) is
     * cancelled one by one with the salon cancellation's side effects, recorded as
     * {@code cancelled_by = 'SALON'} with the reason. Past bookings are left alone.
     *
     * @return how many bookings were cancelled
     */
    int cancelUpcomingForClosedSalon(long businessId, String reason);
}
