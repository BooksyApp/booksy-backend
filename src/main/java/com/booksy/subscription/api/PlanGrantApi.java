package com.booksy.subscription.api;

/** Entitlements other modules may hand out (the referral reward). */
public interface PlanGrantApi {

    /**
     * Grants one extra free month of Pro, stacked after any entitlement the salon
     * already has so two rewards are two months, not one. Returns the grant id.
     */
    long grantFreeMonth(long businessId, String source, String note);
}
