package com.booksy.support.model;

import java.time.Instant;

/** One row of {@code support_tickets}. */
public record SupportTicket(
        long id,
        String ref,
        RequesterType requesterType,
        Long userId,
        Long businessId,
        String email,
        String name,
        TicketCategory category,
        String subject,
        TicketStatus status,
        TicketPriority priority,
        String assignee,
        Long relatedBookingId,
        String locale,
        AuthorType lastAuthorType,
        Instant lastMessageAt,
        Instant createdAt,
        Instant updatedAt,
        Instant resolvedAt) {
}
