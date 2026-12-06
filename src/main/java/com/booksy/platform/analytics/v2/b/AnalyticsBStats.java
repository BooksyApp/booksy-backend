package com.booksy.platform.analytics.v2.b;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Pure helpers of the B analytics (unit-tested without a database). */
public final class AnalyticsBStats {

    private AnalyticsBStats() {}

    /** Rate object {v: 0..100 one decimal | null, num, n}: null (never 0) when the denominator is 0. */
    public static Map<String, Object> rate(long num, long den) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("v", den <= 0 ? null : Math.min(100.0, Math.round(Math.max(num, 0) * 1000.0 / den) / 10.0));
        m.put("num", num);
        m.put("n", den);
        return m;
    }

    /** Percentage 0..100 with one decimal; null when the whole is not positive. */
    public static Double pct(long part, long whole) {
        return whole <= 0 ? null : Math.min(100.0, Math.round(Math.max(part, 0) * 1000.0 / whole) / 10.0);
    }

    /** Linear-interpolation percentile (p in 0..100) of the values; null for an empty list. */
    public static Double percentile(List<Double> values, double p) {
        if (values == null || values.isEmpty()) return null;
        List<Double> s = new ArrayList<>(values);
        Collections.sort(s);
        if (s.size() == 1) return round1(s.get(0));
        double rank = Math.max(0, Math.min(100, p)) / 100.0 * (s.size() - 1);
        int lo = (int) Math.floor(rank);
        int hi = (int) Math.ceil(rank);
        double v = s.get(lo) + (s.get(hi) - s.get(lo)) * (rank - lo);
        return round1(v);
    }

    public static Double median(List<Double> values) {
        return percentile(values, 50);
    }

    public static Double round1(double v) {
        return Math.round(v * 10.0) / 10.0;
    }

    /**
     * Index of the bucket for a value: upper bounds are exclusive, so edges {6, 24, 48} give
     * [0,6) -> 0, [6,24) -> 1, [24,48) -> 2, [48, inf) -> 3.
     */
    public static int bucketIndex(double value, double[] edges) {
        for (int i = 0; i < edges.length; i++) {
            if (value < edges[i]) return i;
        }
        return edges.length;
    }

    /** Counts of values per bucket, in order of labels (labels.length == edges.length + 1). */
    public static List<Map<String, Object>> histogram(List<Double> values, double[] edges, String[] labels) {
        long[] counts = new long[labels.length];
        for (Double v : values) {
            if (v != null) counts[bucketIndex(Math.max(v, 0), edges)]++;
        }
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("bucket", labels[i]);
            m.put("count", counts[i]);
            out.add(m);
        }
        return out;
    }

    /**
     * Referral K-factor as far as it is measurable: qualified referrals per referrer who referred at least one person
     * (invites sent are not tracked, so this is a lower bound of the true viral coefficient). Null without referrers.
     */
    public static Double kFactor(long qualified, long referrers) {
        return referrers <= 0 ? null : Math.round(qualified * 100.0 / referrers) / 100.0;
    }

    /**
     * CAC rule: acquisition spend / salons acquired. Null (never 0) when no spend was recorded for the window or no
     * salon was acquired.
     */
    public static Double cac(BigDecimal spend, long newSalons) {
        if (spend == null || spend.signum() <= 0 || newSalons <= 0) return null;
        return spend.divide(BigDecimal.valueOf(newSalons), 2, RoundingMode.HALF_UP).doubleValue();
    }

    /** Payback in months = CAC / monthly ARPU; null when either is missing or ARPU is not positive. */
    public static Double paybackMonths(Double cac, Double monthlyArpu) {
        if (cac == null || monthlyArpu == null || monthlyArpu <= 0) return null;
        return Math.round(cac / monthlyArpu * 10.0) / 10.0;
    }

    /** Mean with one decimal; null for no values. */
    public static Double mean(List<Double> values) {
        if (values == null || values.isEmpty()) return null;
        double s = 0;
        for (double v : values) s += v;
        return round1(s / values.size());
    }
}
