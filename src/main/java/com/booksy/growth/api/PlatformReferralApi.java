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

    /**
     * A new account signed up with a referral code: records it as SALON (a salon owner, with
     * their new business) or CUSTOMER. Never throws — a bad or self-used code is ignored so
     * it cannot fail a registration.
     */
    void recordSignup(long userId, String code, boolean salon, Long businessId);

    /** A salon referral that just became "paying": who is owed the free month. */
    record SalonReward(long usageId, long referrerBusinessId) {}

    /**
     * The referred salon's first paid subscription invoice succeeded: marks its SALON referral as
     * "became paying" (REWARDED) and returns who is owed. Idempotent: returns null when there is
     * nothing pending (already marked, or the salon was not referred). Never throws.
     */
    SalonReward markSalonBecamePaying(long referredBusinessId);

    /** The reward was credited to the referrer's billing balance; stamps it so it is never credited twice. */
    void markSalonRewardApplied(long usageId);
}
