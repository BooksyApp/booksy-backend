package com.booksy.notification.api;

import java.time.LocalDate;

/** #279: everything the notification module needs to tell a waitlisted client a slot may have opened. */
public record WaitlistNotification(
        Long waitlistEntryId,
        String clientEmail,
        String clientName,
        String serviceName,
        String businessName,
        LocalDate preferredDate,
        String locale   // #306: e.g. "en", "es" — null/blank means "en"
) {}
