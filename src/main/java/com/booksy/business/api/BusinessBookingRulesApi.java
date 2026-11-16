package com.booksy.business.api;

/**
 * #292: the booking-rule settings of a business, published for the booking module
 * to enforce at write time ({@code ModuleBoundariesTest} allows {@code ..business.api..}).
 */
public interface BusinessBookingRulesApi {

    BookingRules rules(long businessId);

    /**
     * LR-09: the salon's time zone ({@code businesses.timezone}). Lead time and booking
     * horizon are measured from "now" where the salon is, not on the UTC server clock.
     * Never null; the launch market's zone (Asia/Baku) when unset or invalid.
     */
    default java.time.ZoneId zone(long businessId) {
        return java.time.ZoneId.of("Asia/Baku");
    }

    /** Defaults (0 lead, 365-day horizon, online booking on, no forced confirmation) when unset. */
    record BookingRules(
            int minLeadTimeMinutes,
            int maxAdvanceDays,
            boolean allowOnlineBooking,
            boolean requireConfirmation) {}
}
