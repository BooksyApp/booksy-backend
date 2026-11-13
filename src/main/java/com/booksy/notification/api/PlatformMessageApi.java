package com.booksy.notification.api;

import java.util.List;

/**
 * Messages the platform sends on its own behalf, rather than a salon's.
 *
 * Booking mail belongs to a booking and carries a salon's name. This is the other kind:
 * an outage notice, a policy change, a campaign to salons that signed up and stalled.
 * Separate contract because the two have different senders, different opt-outs, and
 * different consequences when they go wrong.
 */
public interface PlatformMessageApi {

    /**
     * One email to many people, recorded in the notification log like everything else so
     * a broadcast that failed halfway is visible afterwards.
     *
     * @return how many were queued
     */
    int broadcastEmail(List<String> recipientEmails, String subject, String body);

    /**
     * One text message. False when SMS is not set up (notification.sms.enabled and the
     * Twilio credentials), so a caller can record "not sent" instead of pretending.
     */
    boolean sendSms(String phone, String body);

    /**
     * A push to every device registered to these accounts, addressed by email because
     * that is what {@code device_tokens} is keyed by. Silently does nothing for an account
     * with no device: a customer who has never opened the app is not an error.
     *
     * @return how many devices were pushed to
     */
    int broadcastPush(List<String> ownerEmails, String title, String body);
}
