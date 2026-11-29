package com.booksy.booking.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.platform.payments.StripeGate;
import com.booksy.platform.web.CodedStatusException;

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

    @Test
    void purchases_refusedWhileOnlinePaymentSwitchIsOff() {
        StripeGate gate = mock(StripeGate.class);
        when(gate.isStripeEnabled()).thenReturn(true);
        PaymentService svc = new PaymentService(gate, null);
        // switch defaults to false (no Spring injection here): Stripe being configured is not enough
        CodedStatusException ex = assertThrows(CodedStatusException.class, svc::requireOnlinePaymentsLive);
        assertEquals("ONLINE_PAYMENT_DISABLED", ex.getCode());
        assertEquals(403, ex.getStatusCode().value());

        ReflectionTestUtils.setField(svc, "onlinePaymentsSwitch", true);
        svc.requireOnlinePaymentsLive();
    }
}
