package com.booksy.business.dto;

import java.util.List;

/** A studio's full public profile (GET /api/public/studios/{id}). */
public record PublicStudioDetailDto(
        long id,
        String name,
        String businessAddress,
        Double latitude,
        Double longitude,
        String about,
        String phone,
        String website,
        String category,
        /**
         * customer-app #4: the deposit this salon requires, as a percent. The columns have
         * existed since V41 and BusinessPolicyApi resolves the rate, but no public endpoint
         * exposed it — so a customer booking at a salon that requires 30% up front was never
         * told, and their booking sat unconfirmed with no explanation.
         */
        java.math.BigDecimal depositPercent,
        Integer cancellationWindowHours,
        java.math.BigDecimal lateCancellationFee,
        /** customer-app #4: the salon's own photo; null falls back to the stock image. */
        String coverImageUrl,
        /**
         * Booking policy (V81). The app needs these before a customer picks a time: a
         * salon that has closed online booking should say so on its profile, not accept
         * the whole flow and refuse at the last step.
         */
        Boolean onlineBookingEnabled,
        Integer minBookingNoticeMinutes,
        Integer maxBookingDaysAhead,
        /**
         * The platform has checked this salon. The badge is on the card already; a
         * customer deciding whether to trust a salon is on this page, not the card.
         */
        boolean verified,
        /**
         * The salon's own currency. The column has existed since V17 and no public payload
         * ever carried it, so every price in the app and on the site was rendered in a
         * currency the client had guessed. A salon in Warsaw and one in London both read
         * as whatever the app was compiled with.
         */
        String currency,
        /** Whether to offer a tip at checkout, and the percentages to offer. */
        Boolean tipsEnabled,
        String tipPresets,
        List<PublicServiceDto> services,
        List<PublicStaffDto> staff,
        List<ReviewDto> reviews,
        /** The public reference used in URLs: "krakow-cuts_482913" (V118). */
        String slug,
        /** The salon's gallery (/api/public/uploads/<id>.jpg), in its chosen order. */
        List<String> photos,
        /** The salon's logo (businesses.logo_url), null when it has none. */
        String logoUrl,
        /** The city, from the coordinates (CityLocator), or null when not near a known one. */
        String city,
        /** IANA zone of the salon (businesses.timezone), for "open now" / "closes at". */
        String timezone,
        /** The salon's own accent colour (#RRGGBB) from Branding, or null. */
        String brandColor,
        /** LR-14: "live" for a live İlk 100 member, else null (other states stay internal). */
        String ilk100Status,
        /** FG-W3-08: ticked health and safety practices (HealthSafety codes). */
        List<String> healthSafety,
        /** FG-W3-08: the salon's own note on health and safety, or null. */
        String healthSafetyNote,
        /** UI2-HUBA-038: upcoming closures / custom-hours days (business_hours_exceptions), so the page can say "closed". */
        List<Closure> closures,
        /** Bookings (not cancelled) in the last 7 days. */
        int weekBookings,
        /** The next 3 free start times (local ISO date-time), empty when none or not requested. */
        List<String> nextFreeSlots,
        /** M-12: average of the visible reviews, 1 decimal (same as the directory card); null when there are none. */
        Double ratingAverage,
        /** M-12: number of visible rated reviews (same as the directory card). */
        int reviewCount,
        /** V442: every category slug of the salon, first = primary ({@link #category} is the primary's name). */
        List<String> categories
) {
    /** One exception: a closed range, or (closed=false) custom open/close times on those dates. */
    public record Closure(String startDate, String endDate, boolean closed, String openTime, String closeTime) {}
}
