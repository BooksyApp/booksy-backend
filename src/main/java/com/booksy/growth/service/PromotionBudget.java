package com.booksy.growth.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;

/**
 * The money of one promotion, pro-rated to the minute (one source for the hub and the admin).
 *
 * <p>The salon pays {@code amount} for {@code days} of delivery. Pausing pushes {@code ends_at} out by
 * the paused time, so the delivery time still to run is {@code ends_at - now} while ACTIVE and is frozen
 * at {@code ends_at - paused_at} while PAUSED. spent = amount x elapsed minutes / total minutes.
 */
public final class PromotionBudget {

    private PromotionBudget() {}

    public record Money(BigDecimal paid, BigDecimal spent, BigDecimal remaining, int daysLeft) {}

    /**
     * @param remainingSeconds delivery time still to run (null when the campaign never started)
     */
    public static Money compute(String status, BigDecimal amount, int days, Double remainingSeconds) {
        BigDecimal paid = amount == null ? BigDecimal.ZERO : amount;
        boolean started = "ACTIVE".equals(status) || "PAUSED".equals(status) || "ENDED".equals(status);
        if (!started || days <= 0) {
            return new Money(BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2), BigDecimal.ZERO.setScale(2), 0);
        }
        long totalMin = days * 1440L;
        double rem = "ENDED".equals(status) || remainingSeconds == null ? 0 : Math.max(0, remainingSeconds);
        long remMin = Math.min(totalMin, (long) Math.ceil(rem / 60.0));
        long elapsedMin = totalMin - remMin;
        BigDecimal spent = paid.multiply(BigDecimal.valueOf(elapsedMin))
                .divide(BigDecimal.valueOf(totalMin), 2, RoundingMode.HALF_UP);
        BigDecimal remaining = paid.subtract(spent).setScale(2, RoundingMode.HALF_UP);
        int daysLeft = (int) Math.ceil(Math.min(rem, totalMin * 60.0) / 86400.0);
        return new Money(paid.setScale(2, RoundingMode.HALF_UP), spent, remaining, daysLeft);
    }

    /** Adds the money and ratio fields to one summary row (same numbers wherever it is shown). */
    public static void decorate(Map<String, Object> row) {
        Number amount = (Number) row.get("amount");
        Number days = (Number) row.get("days");
        Number rem = (Number) row.remove("remainingSeconds");
        Money m = compute(String.valueOf(row.get("status")),
                amount == null ? BigDecimal.ZERO : new BigDecimal(amount.toString()),
                days == null ? 0 : days.intValue(), rem == null ? null : rem.doubleValue());
        row.put("paidAmount", m.paid());
        row.put("spentAmount", m.spent());
        row.put("remainingAmount", m.remaining());
        row.put("daysLeft", m.daysLeft());
        long imp = ((Number) row.getOrDefault("impressions", 0)).longValue();
        long clk = ((Number) row.getOrDefault("clicks", 0)).longValue();
        long bookings = ((Number) row.getOrDefault("bookings", 0)).longValue();
        row.put("ctr", imp == 0 ? null : BigDecimal.valueOf(clk).divide(BigDecimal.valueOf(imp), 4, RoundingMode.HALF_UP));
        row.put("costPerClick", clk == 0 ? null : m.spent().divide(BigDecimal.valueOf(clk), 2, RoundingMode.HALF_UP));
        row.put("costPerBooking", bookings == 0 ? null : m.spent().divide(BigDecimal.valueOf(bookings), 2, RoundingMode.HALF_UP));
        long filtered = ((Number) row.getOrDefault("filteredImpressions", 0)).longValue()
                + ((Number) row.getOrDefault("filteredClicks", 0)).longValue();
        row.put("filteredInvalid", filtered);
    }
}
