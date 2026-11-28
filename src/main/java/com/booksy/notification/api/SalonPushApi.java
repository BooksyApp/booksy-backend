package com.booksy.notification.api;

import java.util.Map;

/**
 * Tells the salon owner and the team something happened (new review, waitlist request, stock
 * running low ...) as an in-app inbox entry plus a push to their phones, honouring each
 * person's notification preferences. Fire-and-forget: never throws, never blocks the caller.
 */
public interface SalonPushApi {

    String BOOKING_NEW = "BOOKING_NEW";
    String BOOKING_CANCELLED = "BOOKING_CANCELLED";
    String BOOKING_RESCHEDULED = "BOOKING_RESCHEDULED";
    String BOOKING_LATE = "BOOKING_LATE";
    String NO_SHOW = "NO_SHOW";
    String REVIEW_NEW = "REVIEW_NEW";
    String WAITLIST_NEW = "WAITLIST_NEW";
    String PAYMENT = "PAYMENT";
    String STOCK_LOW = "STOCK_LOW";

    /** All event types a person can switch on or off. */
    java.util.List<String> TYPES = java.util.List.of(BOOKING_NEW, BOOKING_CANCELLED, BOOKING_RESCHEDULED, BOOKING_LATE,
            NO_SHOW, REVIEW_NEW, WAITLIST_NEW, PAYMENT, STOCK_LOW);

    /**
     * @param staffId the specialist the event is about (null = whole salon); people who follow only some specialists are skipped for others
     * @param data    deep-link payload for the app, e.g. {@code bookingId}, {@code route}
     */
    void notifyTeam(long businessId, Long staffId, String type, String title, String body, Map<String, String> data);

    /**
     * A customer wrote to the salon: a push (no inbox row) to the owner's business-app devices, honouring
     * quiet hours. Title is the customer's first name, body the text trimmed to ~120 chars. No-op by default.
     */
    default void newChatMessage(long businessId, String customerName, String text, String conversationId) {
    }

    /** A product's stock moved from {@code before} to {@code after}; alerts whoever's level it crossed. */
    void stockMoved(long businessId, long productId, String productName, int before, int after, int productThreshold);
}
