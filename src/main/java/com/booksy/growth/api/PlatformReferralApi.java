package com.booksy.growth.api;

/**
 * The platform referral programme, for modules outside growth.
 *
 * Booking calls {@link #qualifyOnFirstBooking} when a customer books; growth decides
 * whether that customer was referred and what the referrer is owed.
 */
public interface PlatformReferralApi {

    /**
     * Settles a pending referral for this customer, if they have one and this is their
     * first booking. Never throws: a referral payout must not be able to fail a booking.
     */
    void qualifyOnFirstBooking(String customerEmail, long businessId);
}
