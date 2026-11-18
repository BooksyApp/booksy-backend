package com.booksy.business.api;

/**
 * FG-W3-11: the salon's own paragraph for a booking email, published for the notification
 * module ({@code ModuleBoundariesTest} allows {@code ..business.api..}).
 */
public interface BusinessNotificationTextsApi {

    /** The paragraph for {@code kind} (CONFIRMATION, REMINDER, CANCELLATION) in {@code locale} (az, en, ru), or null when none is set. */
    String customText(long businessId, String kind, String locale);
}
