package com.booksy.growth.api;

import java.math.BigDecimal;

/**
 * #300: the growth module's loyalty surface for other modules.
 *
 * The payment module can call {@link #earnForSale} when a sale is confirmed to award
 * points. It is intentionally NOT wired into PaymentConfirmationService yet (that
 * service was just refactored in #72) — the hook is here so wiring it is a one-liner.
 */
public interface LoyaltyApi {

    /**
     * Award loyalty points to a client for money spent on a completed sale.
     *
     * @return the number of points added (0 when {@code amountSpent <= 0})
     */
    long earnForSale(long businessId, long clientId, BigDecimal amountSpent, Long saleId, Long appointmentId);

    /**
     * salon-hub #32: credit points directly, with a reason, for something that is not a
     * sale — a referral payout being the first case. Separate from {@link #earnForSale}
     * because there is no amount spent to convert and no sale to attribute it to.
     *
     * @return the resulting points balance
     */
    long creditPoints(long businessId, long clientId, long points, String reason);
}
