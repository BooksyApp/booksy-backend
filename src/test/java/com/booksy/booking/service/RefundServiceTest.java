package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** #238 / #242: refund a paid booking; provider first, books after. */
class RefundServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final RefundService svc = new RefundService(jdbc, payments);

    private void appt(String paymentStatus, String intent) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", 55L);
        row.put("business_id", 9L);
        row.put("price", new BigDecimal("40.00"));
        row.put("payment_status", paymentStatus);
        row.put("stripe_payment_intent", intent);
        when(jdbc.queryForMap(contains("FROM appointments WHERE id = ?"), eq(55L))).thenReturn(row);
    }

    @Test
    void fullRefundIssuesStripeThenFlipsStatusAndRecordsRow() {
        appt("PAID", "pi_1");
        when(payments.refund(eq("pi_1"), eq(null), any())).thenReturn("re_1");

        Map<String, Object> out = svc.refundBooking(55L, null, "customer changed mind");

        assertThat(out).containsEntry("status", "COMPLETED").containsEntry("stripeRefundId", "re_1");
        verify(jdbc).update(contains("payment_status = 'REFUNDED'"), eq(55L));
        // sale_id (no sale in this fixture, so null) sits between the booking and the amount.
        verify(jdbc).update(contains("INSERT INTO refunds"), eq(9L), eq(55L), any(),
                eq(new BigDecimal("40.00")), any(), eq("re_1"), eq("customer changed mind"));
        verify(jdbc).update(contains("UPDATE commissions SET status = 'CANCELLED'"), eq(55L));
    }

    @Test
    void refundingAnUnpaidBookingIs409() {
        appt("PENDING", null);
        assertThatThrownBy(() -> svc.refundBooking(55L, null, "x"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("409");
        verify(payments, never()).refund(any(), any(), any());
    }

    @Test
    void stripeFailureLeavesBooksUntouched() {
        appt("PAID", "pi_1");
        when(payments.refund(any(), any(), any()))
                .thenThrow(new ResponseStatusException(org.springframework.http.HttpStatus.BAD_GATEWAY, "boom"));

        assertThatThrownBy(() -> svc.refundBooking(55L, null, "x")).hasMessageContaining("502");
        verify(jdbc, never()).update(contains("payment_status = 'REFUNDED'"), anyLong());
        verify(jdbc, never()).update(contains("INSERT INTO refunds"), any(Object[].class));
    }

    @Test
    void reconcileCancelledSaleRefundsOnlyWhenPaid() {
        when(jdbc.query(contains("SELECT payment_status FROM appointments"), any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(77L)))
                .thenReturn("PENDING");
        svc.reconcileCancelledSale(77L, "sale cancelled");
        verify(payments, never()).refund(any(), any(), any());

        svc.reconcileCancelledSale(null, "sale cancelled"); // no linked appointment → no-op
        verify(jdbc, never()).queryForMap(contains("FROM appointments"), eq((Object) null));
    }

    /** A voided ticket: sale 7 took {@code net} (tip excluded) on a subtotal, with {@code linked} bookings. */
    private void voidedSale(String net, String subtotal, int linked, String bookingLines, String refundedOnSale) {
        appt("PAID", null);
        Map<String, Object> sale = new HashMap<>();
        sale.put("id", 7L);
        sale.put("paid", new BigDecimal(net));
        sale.put("subtotal", new BigDecimal(subtotal));
        sale.put("status", "CANCELLED");
        sale.put("payment_method", "CARD");
        when(jdbc.queryForList(contains("FROM sales WHERE id = ?"), eq(7L))).thenReturn(java.util.List.of(sale));
        when(jdbc.queryForObject(contains("FROM sale_appointments"), eq(Integer.class), any())).thenReturn(linked);
        when(jdbc.queryForObject(contains("FROM sale_items"), eq(BigDecimal.class), any(), any()))
                .thenReturn(new BigDecimal(bookingLines));
        when(jdbc.queryForObject(contains("FROM refunds WHERE sale_id = ? AND booking_id"), eq(BigDecimal.class),
                any(), any())).thenReturn(BigDecimal.ZERO);
        when(jdbc.queryForObject(contains("FROM refunds WHERE sale_id = ? AND status"), eq(BigDecimal.class), any()))
                .thenReturn(new BigDecimal(refundedOnSale));
        when(jdbc.query(contains("SELECT payment_status FROM appointments"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(55L))).thenReturn("PAID");
    }

    private void assertRefunded(String amount) {
        verify(jdbc).update(contains("INSERT INTO refunds"), eq(9L), eq(55L), eq(7L),
                eq(new BigDecimal(amount)), any(), any(), any());
    }

    @Test
    void voidRefundsWhatWasChargedNotTheAppointmentListPrice() {
        voidedSale("32.00", "32.00", 1, "32.00", "0");   // appointment price 40, offer price 32
        svc.reconcileCancelledSale(55L, 7L, "void");
        assertRefunded("32.00");
    }

    @Test
    void saleLevelDiscountIsSpreadAcrossTheVisitLines() {
        voidedSale("63.00", "70.00", 2, "40.00", "0");   // 10% off 70; this booking's line is 40
        svc.reconcileCancelledSale(55L, 7L, "void");
        assertRefunded("36.00");
    }

    @Test
    void refundIsCappedByWhatIsLeftOnTheSale() {
        voidedSale("62.00", "62.00", 1, "62.00", "50.00");   // 50 already went back
        svc.reconcileCancelledSale(55L, 7L, "void");
        assertRefunded("12.00");
    }
}
