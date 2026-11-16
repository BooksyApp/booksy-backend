package com.booksy.support.dto;

import java.time.Instant;

/** The ops view of a ticket: everything, with names resolved so the inbox needs no second lookup. */
public record AdminTicketView(String ref, String requesterType, java.util.UUID userId, java.util.UUID businessId, String businessName,
                              String email, String name, String category, String subject, String status,
                              String priority, String assignee, String bookingRef, String locale,
                              String lastAuthorType, int messageCount,
                              Instant lastMessageAt, Instant createdAt, Instant updatedAt, Instant resolvedAt) {
}
