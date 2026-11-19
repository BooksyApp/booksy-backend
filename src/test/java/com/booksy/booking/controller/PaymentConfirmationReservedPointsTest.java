package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.PaymentConfirmationService;

/** UX-26: points spent at booking are applied by the till once, as a POINTS payment. */
class PaymentConfirmationReservedPointsTest {

    private static final String BOOKING_99 = "6f1c2a3b-0000-4000-8000-000000000099";

    private JdbcTemplate jdbc;
    private PaymentConfirmationService svc;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        lenient().when(jdbc.queryForList(contains("WHERE public_id"), eq(Long.class), any())).thenReturn(List.of(99L));
        // the booking belongs to salon 1
        lenient().when(jdbc.query(contains("SELECT business_id FROM appointments WHERE id = ?"),
                any(ResultSetExtractor.class), any())).thenReturn(1);
        // 1000 points reserved, worth 10.00
        lenient().when(jdbc.query(contains("points_reserved"), any(ResultSetExtractor.class), eq(99L), eq(1)))
                .thenReturn(new long[] {1000L, 1000L});
        lenient().when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"),
                eq(BigDecimal.class), eq(5), eq(1))).thenReturn(new BigDecimal("30.00"));
        lenient().when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(42L);
        svc = new PaymentConfirmationService(jdbc, mock(com.booksy.payment.api.CommissionApi.class),
                mock(com.booksy.booking.service.WalkInAppointmentLinker.class),
                mock(com.booksy.growth.api.PromoApi.class), mock(com.booksy.growth.api.StoredValueApi.class),
                mock(com.booksy.growth.api.LoyaltyApi.class), new com.booksy.platform.money.TaxService(jdbc),
                mock(com.booksy.booking.service.ClientBalanceService.class));
    }

    private Map<String, Object> body() {
        Map<String, Object> item = new HashMap<>();
        item.put("serviceId", 5);
        item.put("quantity", 1);
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("appointmentId", BOOKING_99);
        body.put("items", List.of(item));
        // 30.00 bill, 10.00 already paid in points: the till takes the other 20.00
        body.put("payments", List.of(Map.of("method", "CASH", "amount", 20)));
        return body;
    }

    @Test
    @DisplayName("reserved points are recorded as a POINTS payment and taken off what is due, once")
    void appliesReservedPointsOnce() {
        // first checkout claims the points, any later one finds them already settled
        when(jdbc.update(contains("points_settled = TRUE"), eq(99L), eq(1))).thenReturn(1, 0);

        svc.confirmPayment(body(), null);

        verify(jdbc, times(1)).update(contains("INSERT INTO sale_payments"), eq(42L), eq("POINTS"),
                eq(new BigDecimal("10.00")), eq("1000 points (spent at booking)"));

        // second checkout of the same booking: nothing to claim, so 20.00 no longer covers 30.00
        assertThatThrownBy(() -> svc.confirmPayment(body(), null)).isInstanceOf(ResponseStatusException.class);
        verify(jdbc, times(1)).update(contains("INSERT INTO sale_payments"), eq(42L), eq("POINTS"),
                any(BigDecimal.class), any());
    }

    @Test
    @DisplayName("a booking with no reserved points is charged in full")
    void noReservedPointsNoDiscount() {
        when(jdbc.query(contains("points_reserved"), any(ResultSetExtractor.class), eq(99L), eq(1))).thenReturn(null);

        assertThatThrownBy(() -> svc.confirmPayment(body(), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("30.00 is due");
    }
}
