package com.booksy.subscription.api;

/** The founding-salon offer, for the module that learns a salon's country. */
public interface FoundingOfferApi {

    /**
     * Gives the salon a founding seat if its country still has one and it has none yet.
     * Idempotent. Returns true when the salon holds a seat after the call.
     */
    boolean enrollIfEligible(long businessId, String countryCode);
}
