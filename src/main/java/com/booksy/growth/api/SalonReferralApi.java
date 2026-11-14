package com.booksy.growth.api;

/** Salon-to-salon referral, for the module that registers a new salon. */
public interface SalonReferralApi {

    /**
     * Links a freshly registered salon to the salon whose owner's referral code it used.
     * Never throws and never blocks registration: an unknown or unusable code simply means
     * no link. Returns true when a link was recorded.
     */
    boolean linkReferredSalon(long referredBusinessId, long newOwnerUserId, String code);
}
