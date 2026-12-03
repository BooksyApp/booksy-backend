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
        String coverImageUrl,
        /**
         * The salon's real rating and how many reviews it rests on. The customer app
         * invented both — "5.0" when a salon had any review at all, "4.8" when it had
         * none, and a review count derived from the salon's position in the list, so the
         * same salon showed a different number depending on the sort. Null average means
         * no reviews yet, which the app must show as "New" rather than as a score.
         */
        Double ratingAverage,
        int reviewCount,
        /** Drives the "New" rail: when this salon joined. */
        java.time.LocalDateTime createdAt,
        /** Drives the "Trending" rail: bookings in the last 30 days. */
        int recentBookings,
        /**
         * The salon's real category. The app was deriving one from hasTeam — every salon
         * with staff became "Hair & beauty" and every other one "Salon" — and then built
         * its category tiles out of those two invented labels.
         */
        String category,
        /**
         * customer-app: a salon that has closed online booking still wants to be found and
         * rung, so it stays in the list — but a card that offers a booking flow ending in
         * a refusal is worse than one that says so up front.
         */
        boolean onlineBookingEnabled,
        /**
         * The platform has checked this salon. Set in the back office and shown as a badge
         * on the card — the cheapest trust signal a marketplace has, and one that existed
         * as a database column no client could see.
         */
        boolean verified,
        /**
         * Paid or promoted placement, time-boxed. Sorts to the top of a listing and says
         * so on the card: a promoted result that does not admit it is an advert.
         */
        boolean featured,
        /**
         * The best percentage this salon has off right now, or null when nothing is on
         * offer. Drives the badge on the card: the one thing that makes a customer stop
         * scrolling, and the thing this product could not express at all.
         */
        Double discountPercent,
        /**
         * The day the badge stops being true, or null for an open-ended offer.
         *
         * Sent so a client can retire its own badge. The server already refuses to report
         * an expired offer, but an app that loaded the list yesterday — or was left open
         * over midnight — would go on advertising it until something forced a refresh.
         */
        java.time.LocalDate discountEndsOn,
        /** ISO 4217 — the salon's, so a card in a list prices in its own money. */
        String currency,
        /** The public reference used in URLs: "krakow-cuts_482913" (V118). */
        String slug,
        /** The salon's logo (businesses.logo_url), null when it has none. */
        String logoUrl,
        /**
         * Bayesian average, (C*m + sum) / (C + n) with C=10 and m the mean rating across all
         * reviewed salons. Sort "top rated" by this, not by ratingAverage: one 5-star review
         * must not outrank a salon with 200 reviews at 4.8. Null when the salon has no reviews.
         */
        Double ratingScore,
        /** The visible service that best matches the request's {@code q}, or null. */
        MatchedService matchedService,
        /** The city, from the coordinates (CityLocator), or null when not near a known one. */
        String city,
        /** IANA zone of the salon (businesses.timezone), for "open now". */
        String timezone,
        /**
         * LR-14: "live" when the salon is a live member of the İlk 100 cohort, else null.
         * Other cohort states (applied, waitlist, declined…) are internal and never sent.
         */
        String ilk100Status,
        /**
         * ADS-01: signed impression token of a promoted slot (null for organic rows). The web echoes it
         * back when the card was viewable or tapped; serving it counts nothing.
         */
        @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
        String promoToken,
        /**
         * Open at this moment, in Asia/Baku, from the weekly hours with closures and custom-hours days
         * applied (new web / app cards: "Açıqdır · 21:00-dək").
         */
        boolean openNow,
        /** "HH:mm" the salon next opens (when closed), else null. {@code opensOn} is its date, null when today. */
        String opensAt,
        String opensOn,
        /** Local ISO date-time of the next opening (Asia/Baku), null when open or no opening in 7 days. */
        String nextOpenAt,
        /** "HH:mm" the salon closes today (when open), else null. */
        String closesAt,
        /** Up to 3 service names, the most booked in the last 30 days first. */
        java.util.List<String> topServices,
        /** Up to 3 photo URLs: the gallery, then approved looks. Empty when there are none. */
        java.util.List<String> photos,
        /** Bookings (not cancelled) in the last 7 days. */
        int weeklyBookings,
        /** V442: every category slug of the salon, first = primary ({@link #category} is the primary's name). */
        java.util.List<String> categories
) {
    /** A service picked out because it matches the search text; price is what the customer pays. */
    public record MatchedService(String name, double price, int durationMinutes) {}
}
