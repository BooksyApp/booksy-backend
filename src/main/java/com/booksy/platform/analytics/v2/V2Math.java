package com.booksy.platform.analytics.v2;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure helpers of the analytics v2 read models (unit-tested without a database). */
public final class V2Math {

    /** Below this many observations the UI shows counts only (catalogue small-data rule). */
    public static final int SMALL_N = 10;
    /** Cohorts smaller than this are hidden in retention cells. */
    public static final int MIN_COHORT = 5;

    private V2Math() {}

    /** Percentage 0..100 with one decimal; null when the denominator is not positive (never 0). */
    public static Double pct(long num, long n) {
        if (n <= 0) return null;
        double v = Math.round(Math.max(0, num) * 1000.0 / n) / 10.0;
        return Math.min(v, 100.0);
    }

    /** {v, num, n}: the shape of every percentage the endpoints return. */
    public static Map<String, Object> rate(long num, long n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", pct(num, n));
        m.put("num", num);
        m.put("n", n);
        return m;
    }

    /** Series row with a rate: {t, v, num, n}. */
    public static Map<String, Object> rateRow(LocalDate t, long num, long n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("t", t.toString());
        m.put("v", pct(num, n));
        m.put("num", num);
        m.put("n", n);
        return m;
    }

    /** One decimal. */
    public static double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    public static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }

    /** a / b with two decimals; null when b is not positive. */
    public static Double ratio(double a, long b) {
        return b <= 0 ? null : round2(a / b);
    }

    /** Median of the values; null when empty. */
    public static Double median(List<Double> values) {
        return percentile(values, 0.5);
    }

    /** Linear-interpolation percentile (like percentile_cont); null when empty. */
    public static Double percentile(List<Double> values, double p) {
        if (values == null || values.isEmpty()) return null;
        List<Double> s = new ArrayList<>(values);
        s.sort(Double::compare);
        if (s.size() == 1) return s.get(0);
        double pos = p * (s.size() - 1);
        int lo = (int) Math.floor(pos);
        int hi = (int) Math.ceil(pos);
        return s.get(lo) + (s.get(hi) - s.get(lo)) * (pos - lo);
    }

    /** Index of the first upper bound strictly greater than x (bounds ascending); the last bucket is open-ended. */
    public static int bucketIndex(double x, double[] upperBounds) {
        for (int i = 0; i < upperBounds.length; i++) if (x < upperBounds[i]) return i;
        return upperBounds.length;
    }

    /** Histogram rows [{key,label,count,pct}] with pct against the total (null total 0). */
    public static List<Map<String, Object>> histogram(String[] keys, String[] labels, long[] counts) {
        long total = 0;
        for (long c : counts) total += c;
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < keys.length; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", keys[i]);
            m.put("label", labels[i]);
            m.put("count", counts[i]);
            m.put("pct", pct(counts[i], total));
            out.add(m);
        }
        return out;
    }

    /** Booked minutes over scheduled minutes, 0..100; null when nothing was scheduled. */
    public static Double fillPct(double booked, double scheduled) {
        if (scheduled <= 0) return null;
        return Math.min(100.0, round1(Math.max(0, booked) * 100.0 / scheduled));
    }

    /** Minutes still free (never negative). */
    public static long emptyMinutes(double booked, double scheduled) {
        return Math.max(0L, Math.round(scheduled - Math.min(booked, scheduled)));
    }

    /** Percent change from previous to current; null when the previous value is zero or missing. */
    public static Double deltaPct(Double current, Double previous) {
        if (current == null || previous == null || previous == 0.0) return null;
        return round1((current - previous) * 100.0 / Math.abs(previous));
    }

    /** Week k after the cohort week has fully passed (its Sunday is not after today). */
    public static boolean weekMature(LocalDate cohortWeek, int k, LocalDate today) {
        return !cohortWeek.plusWeeks(k).plusDays(6).isAfter(today);
    }

    /** Retention cell: v is null when the week is not mature yet or the cohort is too small (hidden). */
    public static Map<String, Object> cohortCell(long returned, long size, boolean mature) {
        Map<String, Object> m = new LinkedHashMap<>();
        boolean hidden = size < MIN_COHORT;
        m.put("v", mature && !hidden ? pct(returned, size) : null);
        m.put("num", mature ? returned : null);
        m.put("n", size);
        m.put("mature", mature);
        m.put("hidden", hidden);
        return m;
    }

    /** Wilson 95% interval in percent [lo, hi]; null when n is not positive. */
    public static double[] wilson(long num, long n) {
        if (n <= 0) return null;
        double z = 1.96;
        double p = (double) num / n;
        double denom = 1 + z * z / n;
        double centre = p + z * z / (2.0 * n);
        double margin = z * Math.sqrt((p * (1 - p) + z * z / (4.0 * n)) / n);
        return new double[] {round1(Math.max(0, (centre - margin) / denom) * 100), round1(Math.min(1, (centre + margin) / denom) * 100)};
    }
}
