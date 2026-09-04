package com.booksy.business.api;

/**
 * #292: the booking-rule settings of a business, published for the booking module
 * to enforce at write time ({@code ModuleBoundariesTest} allows {@code ..business.api..}).
 */
public interface BusinessBookingRulesApi {

    BookingRules rules(long businessId);

    /** Defaults (0 lead, 365-day horizon, online booking on, no forced confirmation) when unset. */
    record BookingRules(
            int minLeadTimeMinutes,
            int maxAdvanceDays,
            boolean allowOnlineBooking,
            boolean requireConfirmation) {}
}
