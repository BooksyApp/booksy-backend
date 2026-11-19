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
        String offerNote // salon-offered times, appended to the SMS/push text; null for plain "a slot opened"
) {
    public WaitlistNotification(Long waitlistEntryId, String clientEmail, String clientName, String clientPhone,
                                String serviceName, String businessName, LocalDate preferredDate, String locale) {
        this(waitlistEntryId, clientEmail, clientName, clientPhone, serviceName, businessName, preferredDate, locale, null);
    }
}
