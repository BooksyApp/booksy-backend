package com.booksy.growth.api;

/**
 * Published surface of the growth module for paid placement (#128).
 *
 * <p>Exists for one caller: the booking module's Stripe webhook. Every Stripe event for
 * this platform arrives at one endpoint with one signature to verify, so a promotion that
 * has just been paid for is announced in the same place a booking deposit is — and the
 * webhook cannot reach into another module's services to act on it.
 */
public interface PromotionApi {

    /**
     * Start a promotion whose Checkout session has completed.
     *
     * <p>Never throws, and does nothing for an id it does not recognise: a webhook that
     * 500s is a webhook Stripe retries for three days, and the salon's placement is not
     * worth holding the whole event pipeline open for.
     *
     * @return true when a promotion was actually turned on
     */
    boolean activatePaidPromotion(long promotionId, String paymentIntentId);

    /**
     * Order promoted salons for one list, fairest first, and cap how many appear.
     *
     * <p>Given the promoted salons that would have been shown anyway — the caller has
     * already filtered by area — this decides which of them go to the top and in what
     * order. Least delivered today goes first, so more buyers than places does not mean one
     * salon taking every impression.
     *
     * <p>Never throws and falls back to the input order: an advert is not worth failing a
     * salon list for.
     *
     * @param limit ignored when higher than the platform's own cap
     * @return a prefix of the promoted ids, at most {@code limit} long
     */
    java.util.List<Long> rankPromoted(java.util.List<Long> promotedBusinessIds, int limit);

    /** How many promoted salons one list may carry, as the back office has it. */
    int maxPerList();

    /**
     * Sign an impression token for each promoted salon in a list that is being served. Nothing is
     * counted here: the web reports a viewable impression or a click carrying the token.
     *
     * @param positions business id to its 1-based place in the list
     * @param placement "home", "list" or "search"
     * @return business id to token, only for salons with a running promotion; never throws
     */
    java.util.Map<Long, String> issueTokens(java.util.Map<Long, Integer> positions, String placement);

    /** Credit a new booking to the promotion its customer last clicked within 7 days. Never throws. */
    void attributeBooking(long businessId, long bookingId, String customerEmail);

    /** Measured results and money of promotions (one query for hub and admin); any filter may be null. */
    java.util.List<java.util.Map<String, Object>> reports(Long businessId, String status, int limit);

    /**
     * Admin-granted free placement for a salon, recorded as such (never as a purchase).
     * {@code businesses.is_promoted} follows from it.
     */
    void grantFreePromotion(long businessId, int days, String actor, String note);

    /** Removes admin-granted free placement; paid promotion is untouched. */
    void revokeFreePromotion(long businessId);

    /**
     * Starts paid placement for {@code days} that an admin custom charge has just been paid for
     * ({@code amount}/{@code currency} are what was paid). Call once per payment.
     */
    void startPaidCustomPromotion(long businessId, int days, java.math.BigDecimal amount, String currency,
                                  String paymentRef);
}
