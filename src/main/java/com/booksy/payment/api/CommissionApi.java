package com.booksy.payment.api;

import java.math.BigDecimal;
import java.util.List;

/**
 * Published surface of the payment module for recording staff commissions (#59).
 *
 * Commission <em>rules</em> were stored but nothing ever produced <em>earnings</em>.
 * The booking module calls this when a sale is confirmed; the implementation matches
 * each line against the business's active {@code commission_rules} and inserts a
 * {@code commissions} row.
 */
public interface CommissionApi {

    /** One sold service: the staff who performed it, its catalog service/category, and the amount charged. */
    record SaleLine(Long staffId, Long serviceId, String category, BigDecimal saleAmount) {}

    /**
     * Record commissions for the lines of one sale. Never throws — a commission
     * failure must not roll back the sale. Returns the number of commission rows written.
     */
    int recordSaleCommissions(long businessId, Long saleId, Long appointmentId, List<SaleLine> lines);

    /** FG-W6-08: the share (0-1] of one sold service on a sale that was refunded. */
    record Reversal(Long serviceId, BigDecimal share) {}

    /**
     * Takes back {@code share} of the commissions written for {@code serviceId} on this sale, as
     * negative PENDING rows (a clawback on the next payout). Never throws, like the recording.
     * Returns the number of reversal rows written.
     */
    int reverseSaleCommissions(long businessId, long saleId, List<Reversal> reversals);
}
