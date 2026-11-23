package com.booksy.growth.lead;

import java.time.Instant;
import java.util.UUID;

public record SalonLead(long id, UUID publicId, String salonName, String contactName, String phone, String email,
                        String address, String instagram, String preferredTime, String message, String source,
                        String locale, String status, String adminNotes, String assignedTo, String clientPlatform,
                        Instant createdAt, Instant lastSubmittedAt, Instant updatedAt) {
}
