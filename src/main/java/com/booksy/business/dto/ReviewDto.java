package com.booksy.business.dto;

import java.time.LocalDateTime;

public record ReviewDto(
        Long id,
        Long businessId,
        Long userId,
        Long staffId,
        java.util.UUID appointmentId,
        Integer rating,
        String comment,
        LocalDateTime createdAt,
        /**
         * Who wrote it. user_id was never set on submit, so no reader could name the
         * author and both clients were reduced to omitting it — salon-hub said as much in
         * a comment on its reviews page. A review nobody signed is worth less to the salon
         * reading it and to the customer deciding on it.
         *
         * First name only: enough to make the review a person, not enough to publish a
         * customer's full identity next to their opinion of a business.
         */
        String authorName,
        /** The salon's public answer, and when it was posted. Null until they reply. */
        String reply,
        LocalDateTime repliedAt,
        /**
         * What the review is actually about.
         *
         * A star rating with a name told a customer nothing they could use: five stars for
         * a fringe trim and five stars for balayage are not the same recommendation, and a
         * salon reading its own reviews could not tell which stylist earned one.
         */
        String serviceName,
        String staffName,
        /** Photo URLs the customer attached (/api/public/uploads/<id>.jpg), at most three. */
        java.util.List<String> photos,
        /** The team member's photo (staff.avatar_url), null for initials. */
        String staffAvatarUrl
) {}
