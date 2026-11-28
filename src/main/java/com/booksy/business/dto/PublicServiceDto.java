package com.booksy.business.dto;

/** A bookable service in a studio's public profile. */
public record PublicServiceDto(
        long id,
        String name,
        int durationMinutes,
        /** What the customer pays. Already discounted when an offer is running. */
        double price,
        String description,
        String serviceType,
        String category,
        /**
         * The price before the offer, or null when there is no offer.
         *
         * Sent as well as the discounted one rather than instead of it, because a struck
         * -through price is the whole point: "120" tells a customer nothing, "180 120"
         * tells them to book today.
         */
        Double originalPrice,
        /** The percentage off, for the badge. Null when nothing is on offer. */
        Double discountPercent,
        /** What the salon wants the badge to say, when the percentage is not the point. */
        String discountLabel,
        /** The day the offer stops, or null for an open-ended one. Lets a client with
         *  stale data retire its own struck-through price. */
        java.time.LocalDate discountEndsOn,
        /** Delivered at the client's address / online rather than at the salon. */
        boolean mobileService,
        boolean virtualAppointment,
        /** What the salon asks at booking: [{text, required}]. Empty when nothing is asked. */
        java.util.List<java.util.Map<String, Object>> questions,
        /** Shown to the customer once booked. */
        String messageToClient,
        /** FG-W3-02: travel fee for a mobile service, or null. */
        java.math.BigDecimal travelFee,
        /** FG-W3-02: where a mobile service is offered (free text), or null. */
        String serviceArea,
        /** FIXED or FROM (minimum price); the public site shows FROM as "from X". */
        String priceType,
        /** The service photo (services.image_url), else the newest approved look of it; null when none. */
        String photoUrl,
        /** Bookings of this service in the last 30 days (not cancelled). */
        int bookingCount30d,
        /** B-05: a combo (visit package): booked as its steps in order, never as one long service. */
        boolean combo,
        /** B-05: the combo's steps in order, [{serviceId, name, durationMinutes}]; empty for an ordinary service. */
        java.util.List<java.util.Map<String, Object>> steps,
        /** M-02: upper end of a RANGE price (price is the lower end); null for other price types. */
        java.math.BigDecimal priceMax
) {}
