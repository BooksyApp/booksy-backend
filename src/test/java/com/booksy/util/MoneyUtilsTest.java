package com.booksy.util;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

public class MoneyUtilsTest {

    @Test
    public void toBigDecimal_convertsStringAndNumber_andRespectsScale() {
        BigDecimal a = MoneyUtils.toBigDecimal("12.345");
        assertEquals(new BigDecimal("12.35"), a);

        BigDecimal b = MoneyUtils.toBigDecimal(1.2);
        assertEquals(new BigDecimal("1.20"), b);
    }

    @Test
    public void lineItemMath_hasNoBinaryFloatingPointArtifact() {
        // #311: `unitPrice 0.1 x quantity 3` used to yield 0.30000000000000004 in the
        // live checkout response when computed in double.
        BigDecimal unit = MoneyUtils.toBigDecimal("0.1");
        BigDecimal total = unit.multiply(BigDecimal.valueOf(3))
                .setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        assertEquals(new BigDecimal("0.30"), total);
        assertEquals("0.30", total.toPlainString());
    }

    @Test
    public void toBigDecimalOrNull_returnsNullForZero() {
        assertNull(MoneyUtils.toBigDecimalOrNull(0));
        assertNull(MoneyUtils.toBigDecimalOrNull("0.00"));
    }

    @Test
    public void arithmetic_scale_and_rounding() {
        BigDecimal a = MoneyUtils.toBigDecimal("0.10");
        BigDecimal b = MoneyUtils.toBigDecimal("0.20");
        BigDecimal sum = a.add(b).setScale(MoneyUtils.SCALE, MoneyUtils.ROUNDING);
        assertEquals(new BigDecimal("0.30"), sum);
    }
}
