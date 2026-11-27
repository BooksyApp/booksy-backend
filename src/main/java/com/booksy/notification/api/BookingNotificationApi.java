package com.booksy.notification.api;

/**
 * Published, in-process surface of the notification module. The only part of
 * {@code com.booksy.notification} another module may import (see {@code ModuleBoundariesTest}).
 *
 * Implementations must not throw: a notification failure never fails the caller's
 * business transaction.
 */
public interface BookingNotificationApi {

    void bookingConfirmed(BookingNotification notification);

    /** The salon confirms bookings by hand: the customer is told the request reached the salon and waits for its answer. */
    void bookingPending(BookingNotification notification);

    /** The salon turned a still-pending request down (the note carries its reason, when it gave one). */
    void bookingDeclined(BookingNotification notification);

    void bookingCancelled(BookingNotification notification);

    /** The salon cancelled one service of a multi-service visit; the rest of the visit stands. */
    void visitServiceCancelled(BookingNotification notification);

    /** #266: a booking moved to a new date/time — a distinct message, not a fresh confirmation. */
    void bookingRescheduled(BookingNotification notification);

    /** #241: a pre-appointment reminder, fired by a scheduled job — not tied to any booking-state change. */
    void bookingReminder(BookingNotification notification);

    /** #279: tells a waitlisted client a slot may have opened up for what they wanted. */
    void waitlistSlotOpened(WaitlistNotification notification);

    /** salon-hub: ask a customer who has been and paid to review the visit. */
    void reviewRequested(BookingNotification notification);

    /**
     * The card was declined and the slot is being held. One message, with what to do
     * about it — a customer whose payment failed does not need telling twice.
     */
    void paymentFailed(BookingNotification notification);

    /**
     * LR-01: email the salon (owner and the booked staff member) about a customer's own new
     * booking, cancellation or reschedule. One email per multi-service visit; honours the
     * salon's "booking alerts" switch.
     */
    void salonAlert(SalonBookingAlert alert);
}
