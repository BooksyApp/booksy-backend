package com.booksy.growth.api;

import java.math.BigDecimal;

/**
 * #303: promo-code validation for the payment / sales module.
 *
 * A sale can call {@link #discountFor} to resolve the discount a code applies to a
 * subtotal, then {@link #markUsed} once the sale is recorded. Not wired into the
 * sale path yet (that path was refactored in #72) — the contract is here so it is
 * a small follow-up.
 */
public interface PromoApi {

    /** The discount the code applies to {@code subtotal}, or throws a 4xx if it doesn't apply. */
    BigDecimal discountFor(long businessId, String code, BigDecimal subtotal);

    /** Increment the code's usage counter (call once the sale that used it is committed). */
    void markUsed(long businessId, String code);

    /** Discount for a booking that already reserved its use (no limit/date re-check). */
    BigDecimal discountForReserved(long businessId, String code, BigDecimal subtotal);

    /** Atomically takes one use for a booking; false when the code is used up or inactive. */
    boolean reserve(long businessId, String code);
}
