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

    void bookingCancelled(BookingNotification notification);
}
