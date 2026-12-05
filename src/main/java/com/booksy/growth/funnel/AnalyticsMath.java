package com.booksy.growth.funnel;

/** Small pure helpers of the analytics read models (unit-tested without a database). */
final class AnalyticsMath {

    private AnalyticsMath() {}

    /** part / whole as a percentage 0..100 with one decimal; 0 when whole is not positive; clamped to 100. */
    static double pct(long part, long whole) {
        if (whole <= 0 || part <= 0) return 0.0;
        double v = Math.round(part * 1000.0 / whole) / 10.0;
        return Math.min(v, 100.0);
    }

    /** Average rating with two decimals; null when there is no rating. */
    static Double average(long sum, long count) {
        return count <= 0 ? null : Math.round(sum * 100.0 / count) / 100.0;
    }
}
