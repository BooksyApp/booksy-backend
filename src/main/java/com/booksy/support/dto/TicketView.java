package com.booksy.support.dto;

import java.time.Instant;

/**
 * What the person who opened a ticket may see. No assignee, no priority, no ids of other
 * people: those are ops' working fields.
 */
public record TicketView(String ref, String requesterType, String category, String subject, String status,
                         String name, String email, String bookingRef, java.util.UUID businessId,
                         Instant createdAt, Instant updatedAt, Instant lastMessageAt, Instant resolvedAt) {
}
