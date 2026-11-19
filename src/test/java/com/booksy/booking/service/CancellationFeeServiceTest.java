package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** FG-W6-02: the late fee comes out of the deposit first, the card second; a free cancel returns the deposit. */
class CancellationFeeServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final SavedCardService cards = mock(SavedCardService.class);
    private final CancellationFeeService svc = new CancellationFeeService(jdbc, payments, cards);

    private void booking(boolean depositPaid, String deposit, String paymentStatus) {
        when(jdbc.queryForList(contains("FROM appointments WHERE id = ?"), eq(5L))).thenReturn(List.of(Map.of(
                "business_id", 9L, "deposit_paid", depositPaid, "deposit_amount", new BigDecimal(deposit),
                "payment_status", paymentStatus, "stripe_payment_intent", "pi_dep")));
        when(payments.isStripeEnabled()).thenReturn(true);
    }

    @Test
    @DisplayName("deposit larger than the fee: fee kept, the rest of the deposit refunded")
    void feeRetainedFromDeposit() {
        booking(true, "30.00", "PENDING");
        when(payments.refund(eq("pi_dep"), eq(new BigDecimal("20.00")), anyString(), anyString())).thenReturn("re_1");

        BigDecimal got = svc.settle(5L, "a@b.c", new BigDecimal("10.00"));

        assertThat(got).isEqualByComparingTo("10.00");
        verify(jdbc).update(contains("cancellation_fee_status"), eq("RETAINED"), eq(new BigDecimal("10.00")), any(), eq(5L));
        verify(cards, never()).chargeSaved(anyString(), org.mockito.ArgumentMatchers.anyLong(), any(), any(), anyString(), anyString());
    }

    @Test
    @DisplayName("fee beyond the deposit: the deposit is kept and the rest is charged to the saved card")
    void remainderChargedToSavedCard() {
        booking(true, "10.00", "PENDING");
        when(cards.hasSavedCard("a@b.c")).thenReturn(true);
        when(cards.chargeSaved(eq("a@b.c"), eq(5L), eq(new BigDecimal("15.00")), any(), anyString(), anyString()))
                .thenReturn(Map.of("paid", true, "paymentIntentId", "pi_fee"));

        BigDecimal got = svc.settle(5L, "a@b.c", new BigDecimal("25.00"));

        assertThat(got).isEqualByComparingTo("25.00");
        verify(payments, never()).refund(anyString(), any(), anyString(), anyString());
        verify(jdbc).update(contains("cancellation_fee_status"), eq("CHARGED"), eq(new BigDecimal("25.00")), eq("pi_fee"), eq(5L));
    }

    @Test
    @DisplayName("no deposit, no card: the fee is recorded as owed, nothing is charged")
    void owedWhenNothingCanBeTaken() {
        booking(false, "0.00", "PENDING");
        when(cards.hasSavedCard(anyString())).thenReturn(false);

        assertThat(svc.settle(5L, "a@b.c", new BigDecimal("10.00"))).isEqualByComparingTo("0");
        verify(jdbc).update(contains("cancellation_fee_status"), eq("OWED"), eq(BigDecimal.ZERO), any(), eq(5L));
    }

    @Test
    @DisplayName("cancelled in time: the whole deposit goes back, no fee row")
    void freeCancelReturnsDeposit() {
        booking(true, "30.00", "PENDING");
        when(payments.refund(eq("pi_dep"), eq(new BigDecimal("30.00")), anyString(), anyString())).thenReturn("re_2");

        svc.settle(5L, "a@b.c", BigDecimal.ZERO);

        verify(payments).refund(eq("pi_dep"), eq(new BigDecimal("30.00")), anyString(), eq("cancel-refund-5"));
        verify(jdbc, never()).update(contains("cancellation_fee_status"), any(Object[].class));
    }

    @Test
    @DisplayName("Stripe off: nothing moves, a fee that applies is just recorded")
    void stripeOffRecordsOnly() {
        when(jdbc.queryForList(contains("FROM appointments WHERE id = ?"), eq(5L))).thenReturn(List.of(Map.of(
                "business_id", 9L, "deposit_paid", false, "deposit_amount", BigDecimal.ZERO,
                "payment_status", "PENDING", "stripe_payment_intent", "")));
        when(payments.isStripeEnabled()).thenReturn(false);

        svc.settle(5L, "a@b.c", new BigDecimal("10.00"));

        verify(payments, never()).refund(anyString(), any(), anyString(), anyString());
        verify(jdbc).update(contains("cancellation_fee_status"), eq("OWED"), eq(BigDecimal.ZERO), any(), eq(5L));
    }
}
