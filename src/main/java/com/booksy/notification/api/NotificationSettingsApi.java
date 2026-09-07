package com.booksy.notification.api;

/**
 * Whether a business wants a given notification sent, and how far ahead its reminders go.
 *
 * Exposed through the module's api package because the booking module's reminder job needs
 * the lead time, and the notification sender needs the per-event switch.
 */
public interface NotificationSettingsApi {

    /**
     * @param eventType one of the BOOKING_* / REVIEW_REQUEST types the sender switches on
     * @return false only when the business has explicitly turned that notification off
     */
    boolean isEnabled(long businessId, String eventType);

    /** Hours before the appointment a reminder should go out. Defaults to 24. */
    int reminderHoursBefore(long businessId);
}
