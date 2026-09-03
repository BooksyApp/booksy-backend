package com.booksy.util;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Small helper utilities for consistent monetary arithmetic.
 */
public final class MoneyUtils {
    public static final int SCALE = 2;
    public static final RoundingMode ROUNDING = RoundingMode.HALF_UP;

    private MoneyUtils() {
    }

    public static BigDecimal toBigDecimal(Object v) {
        if (v == null) return BigDecimal.ZERO.setScale(SCALE, ROUNDING);
        if (v instanceof BigDecimal) return ((BigDecimal) v).setScale(SCALE, ROUNDING);
        if (v instanceof Number) return new BigDecimal(((Number) v).toString()).setScale(SCALE, ROUNDING);
        try {
            return new BigDecimal(v.toString()).setScale(SCALE, ROUNDING);
        } catch (Exception e) {
            return BigDecimal.ZERO.setScale(SCALE, ROUNDING);
        }
    }

    public static BigDecimal toBigDecimalOrNull(Object v) {
        if (v == null) return null;
        BigDecimal bd = toBigDecimal(v);
        return bd.compareTo(BigDecimal.ZERO) == 0 ? null : bd;
    }
}
