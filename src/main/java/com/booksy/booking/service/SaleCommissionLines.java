package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

import com.booksy.payment.api.CommissionApi;
import com.booksy.util.MoneyUtils;

/**
 * #34 / #29: how a sale's commissionable base is split across its lines, in one place.
 *
 * Both sale-creation paths need it — {@code PaymentConfirmationService} (POS confirm)
 * and {@code SalesService} (POST /api/sales) — and getting it subtly different in each
 * is how #34 happened: one prorated against a total that included the tip, the other
 * recorded no commissions at all.
 */
final class SaleCommissionLines {

    private SaleCommissionLines() {}

    /** One sold line, before the discount is shared out. */
    record Gross(Long staffId, Long serviceId, String serviceType, BigDecimal amount) {}

    /**
     * Share {@code subtotal - discount} across the lines pro-rata by gross amount.
     *
     * @param netSale  the discounted sale value. NEVER the sale total: that includes the
     *                 tip, which is the staff member's own money and is not a commission
     *                 base (#34).
     * @return one {@link CommissionApi.SaleLine} per input line, whose amounts sum to
     *         exactly {@code netSale} — the rounding residue from the split lands on the
     *         last nonzero line.
     */
    static List<CommissionApi.SaleLine> prorate(List<Gross> lines, BigDecimal subtotal, BigDecimal netSale) {
        List<CommissionApi.SaleLine> out = new ArrayList<>(lines.size());
        if (netSale.signum() <= 0 || subtotal.signum() <= 0) return out;

        boolean discounted = netSale.compareTo(subtotal) != 0;
        int lastNonZero = -1;
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).amount().signum() > 0) lastNonZero = i;
        }

        BigDecimal allocated = BigDecimal.ZERO;
        for (int i = 0; i < lines.size(); i++) {
            Gross g = lines.get(i);
            BigDecimal net = g.amount();
            if (discounted && g.amount().signum() > 0) {
                net = g.amount().multiply(netSale).divide(subtotal, MoneyUtils.SCALE, MoneyUtils.ROUNDING);
                if (i == lastNonZero) net = netSale.subtract(allocated);
                allocated = allocated.add(net);
            }
            out.add(new CommissionApi.SaleLine(g.staffId(), g.serviceId(), g.serviceType(), net));
        }
        return out;
    }
}
