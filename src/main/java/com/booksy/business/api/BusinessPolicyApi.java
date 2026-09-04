package com.booksy.business.api;

import java.math.BigDecimal;

/**
 * #244 / #302 / #308: the deposit + cancellation policy of a business, published for
 * the booking / payment modules to consult through the module boundary
 * ({@code ModuleBoundariesTest} allows {@code ..business.api..} only).
 *
 * <p>Enforcement (deposit-gated bookings, late-cancel fees) lives in the calling
 * modules; this is just the read.
 */
public interface BusinessPolicyApi {

    /** The effective deposit percent (0–100) for a service — the service override, else the business default, else 0. */
    BigDecimal depositPercent(long businessId, Long serviceId);

    /**
     * The cancellation-fee owed for cancelling {@code hoursBeforeStart} before an
     * appointment starts: {@code late_cancellation_fee} when inside the window,
     * otherwise 0. A window of 0 (the default) means no policy — always 0.
     */
    BigDecimal cancellationFee(long businessId, long hoursBeforeStart);

    CancellationPolicy cancellationPolicy(long businessId);

    record CancellationPolicy(int windowHours, BigDecimal lateFee) {}
}
