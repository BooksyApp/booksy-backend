package com.booksy.notification.api;

import java.time.LocalDate;

/** #279: everything the notification module needs to tell a waitlisted client a slot may have opened. */
public record WaitlistNotification(
        Long waitlistEntryId,
        String clientEmail,
        String clientName,
        // #287: the SMS channel needs a number. A slot opening is the most time-sensitive
        // message in the product — email alone means the client learns about it too late.
        String clientPhone,
        String serviceName,
        String businessName,
        LocalDate preferredDate,
        String locale,   // #306: e.g. "en", "es" — null/blank means "en"
        String offerNote, // salon-offered times / the slot on offer / what the customer asked for
        // Waitlist v2: null = the original "a slot opened" message; JOINED = confirmation to the
        // customer; OFFER = a held slot with a one-click claim link; SALON_JOINED = told to the salon.
        String kind,
        Long businessId) {

    public static final String JOINED = "JOINED";
    public static final String OFFER = "OFFER";
    public static final String SALON_JOINED = "SALON_JOINED";

    public WaitlistNotification(Long waitlistEntryId, String clientEmail, String clientName, String clientPhone,
                                String serviceName, String businessName, LocalDate preferredDate, String locale,
                                String offerNote) {
        this(waitlistEntryId, clientEmail, clientName, clientPhone, serviceName, businessName, preferredDate, locale,
                offerNote, null, null);
    }

    public WaitlistNotification(Long waitlistEntryId, String clientEmail, String clientName, String clientPhone,
                                String serviceName, String businessName, LocalDate preferredDate, String locale) {
        this(waitlistEntryId, clientEmail, clientName, clientPhone, serviceName, businessName, preferredDate, locale,
                null, null, null);
    }
}
