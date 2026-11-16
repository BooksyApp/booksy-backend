package com.booksy.support.model;

import java.time.Instant;

/** One row of {@code support_messages}. */
public record SupportMessage(
        long id,
        java.util.UUID publicId,
        long ticketId,
        AuthorType authorType,
        Long authorId,
        String authorName,
        String body,
        boolean internal,
        Instant createdAt) {
}
