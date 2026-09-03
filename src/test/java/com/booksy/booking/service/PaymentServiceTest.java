package com.booksy.booking.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PaymentServiceTest {

    @Test
    void toCents_roundsHalfUp() {
        // 10.005 -> 1000.5 cents -> rounds to 1001
        BigDecimal amount = new BigDecimal("10.005");
        long cents = PaymentService.toCents(amount);
        assertEquals(1001L, cents);

        // 10.004 -> 1000.4 cents -> rounds to 1000
        amount = new BigDecimal("10.004");
        cents = PaymentService.toCents(amount);
        assertEquals(1000L, cents);

        // exact cents
        amount = new BigDecimal("10.50");
        cents = PaymentService.toCents(amount);
        assertEquals(1050L, cents);
    }
}
