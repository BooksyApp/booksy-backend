package com.booksy.subscription.api;

/**
 * What a salon's plan lets it do, for the request filter and other modules.
 *
 * <p>The effective plan is the highest of the paid subscription and every entitlement
 * (legacy, founding, referral, admin) that is live right now. Never throws: a plan lookup
 * that fails must not lock a salon out, so callers get the most permissive answer on error.
 */
public interface PlanAccessApi {

    /** The salon's effective plan key: {@code start}, {@code pro} or {@code studio}. */
    String effectivePlan(long businessId);

    /** Whether the salon's effective plan includes this gated feature. Unknown features are open. */
    boolean hasFeature(long businessId, String featureKey);

    /** The cheapest plan key that includes the feature, or null for an ungated one. */
    String requiredPlan(String featureKey);

    /** How many active staff the salon may have. */
    int maxStaff(long businessId);
}
