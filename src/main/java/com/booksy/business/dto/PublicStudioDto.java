package com.booksy.business.dto;

/** A studio as it appears in the public discovery list (GET /api/public/studios). */
public record PublicStudioDto(
        long id,
        String name,
        String businessAddress,
        Double latitude,
        Double longitude,
        Double minPrice,
        boolean hasTeam,
        boolean hasReviews,
        /**
         * customer-app #4: every salon rendered the same stock photo because there was
         * nowhere to put a real one. Null keeps that fallback.
         */
        String coverImageUrl
) {}
