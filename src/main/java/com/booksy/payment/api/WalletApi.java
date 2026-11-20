package com.booksy.payment.api;

import java.math.BigDecimal;

/**
 * Published surface of the booqi customer wallet for the booking module (till payments, refunds,
 * the Stripe webhook). Every method is idempotent on its key. The wallet is behind the platform
 * flag {@code wallet.enabled}; only {@link #chargeByCode} and {@link #isEnabled} look at it,
 * because a refund or a paid top-up must still land when the flag is turned off later.
 */
public interface WalletApi {

    /** A wallet debit taken at a till. {@code txnId} is what the sale is later attached to. */
    record PosCharge(long txnId, BigDecimal amount, String customerName, boolean replay) {}

    boolean isEnabled();

    /**
     * Debits the wallet whose one-time code the customer showed, in favour of the salon, and
     * creates the payable to it. 404 when the flag is off; 400 for a wrong or expired code.
     */
    PosCharge chargeByCode(long businessId, String code, BigDecimal amount, String idempotencyKey);

    /** Links the charge (and the salon's payable) to the sale it paid for. */
    void attachSale(long txnId, long saleId);

    /** Gives a charge back in full and voids its payable: the sale could not be recorded. */
    void reverseCharge(long txnId, String reason);

    /** How much of the sale was paid from a wallet and has not been refunded yet. */
    BigDecimal refundableOnSale(long saleId);

    /**
     * Returns {@code amount} (at most {@link #refundableOnSale}) to the wallet that paid the sale
     * and offsets the salon's payable. Returns what was actually returned.
     */
    BigDecimal refundSale(long saleId, BigDecimal amount, String idempotencyKey);

    /** The verified provider event for a top-up session: credits once, whatever the redeliveries. */
    void onTopupPaid(String providerRef, String topupRef, BigDecimal amountPaid);
}
