package com.booksy.subscription.api;

/** Read-only view of a salon's paid booqi subscription, for modules that must not bill. */
public interface SalonSubscriptionApi {

    /**
     * True when the salon has a provider subscription that will still charge: trialing,
     * active or past due, and not already set to end at the period end.
     */
    boolean willStillCharge(long businessId);
}
