package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.service.PaymentConfirmationService;

/** One visit, one ticket: several appointments settled by a single sale. */
class PaymentConfirmationVisitTicketTest {

    private static final String A1 = "6f1c2a3b-0000-4000-8000-000000000011";
    private static final String A2 = "6f1c2a3b-0000-4000-8000-000000000012";

    private JdbcTemplate jdbc;
    private PaymentConfirmationService svc;
    private String cancelledState = "CONFIRMED";

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        lenient().when(jdbc.queryForList(contains("WHERE public_id"), eq(Long.class), any())).thenAnswer(inv -> {
            UUID u = (UUID) inv.getArgument(2);
            return List.of(u.toString().equals(A1) ? 11L : 12L);
        });
        lenient().when(jdbc.query(contains("SELECT business_id FROM appointments WHERE id = ?"),
                any(ResultSetExtractor.class), any())).thenReturn(1);
        lenient().when(jdbc.query(contains("SELECT payment_status FROM appointments"),
                any(ResultSetExtractor.class), any(), any())).thenReturn("UNPAID");
        lenient().when(jdbc.query(contains("SELECT status FROM appointments"),
                any(ResultSetExtractor.class), any(), any())).thenAnswer(inv -> cancelledState);
        lenient().when(jdbc.update(contains("payment_status = 'PAID', status = 'COMPLETED'"), any(), any(), any()))
                .thenReturn(1);
        lenient().when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"),
                eq(BigDecimal.class), eq(5), eq(1))).thenReturn(new BigDecimal("20.00"));
        lenient().when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"),
                eq(BigDecimal.class), eq(6), eq(1))).thenReturn(new BigDecimal("10.00"));
        lenient().when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(42L);
        svc = new PaymentConfirmationService(jdbc, mock(com.booksy.payment.api.CommissionApi.class),
                mock(com.booksy.booking.service.WalkInAppointmentLinker.class),
                mock(com.booksy.growth.api.PromoApi.class), mock(com.booksy.growth.api.StoredValueApi.class),
                mock(com.booksy.growth.api.LoyaltyApi.class), new com.booksy.platform.money.TaxService(jdbc),
                mock(com.booksy.booking.service.ClientBalanceService.class));
    }

    private Map<String, Object> line(int serviceId, String appointment) {
        Map<String, Object> item = new HashMap<>();
        item.put("serviceId", serviceId);
        item.put("quantity", 1);
        item.put("appointmentId", appointment);
        return item;
    }

    private Map<String, Object> visitBody() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("appointmentIds", List.of(A1, A2));
        body.put("items", List.of(line(5, A1), line(6, A2)));
        body.put("payments", List.of(Map.of("method", "CASH", "amount", 30)));
        return body;
    }

    @Test
    @DisplayName("a multi-appointment sale is one sale, one line per service, and marks every appointment paid")
    void oneTicketForTheWholeVisit() {
        Map<String, Object> out = svc.confirmPayment(visitBody(), null);

        assertThat(out).containsEntry("saleId", 42L).containsEntry("appointmentUpdated", true);
        verify(jdbc, times(1)).queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class));
        verify(jdbc, times(2)).update(contains("INSERT INTO sale_items"), any(Object[].class));
        verify(jdbc).update(contains("INSERT INTO sale_appointments"), eq(42L), eq(11L));
        verify(jdbc).update(contains("INSERT INTO sale_appointments"), eq(42L), eq(12L));
        verify(jdbc).update(contains("payment_status = 'PAID', status = 'COMPLETED'"), any(), eq(11L), eq(1));
        verify(jdbc).update(contains("payment_status = 'PAID', status = 'COMPLETED'"), any(), eq(12L), eq(1));
    }

    @Test
    @DisplayName("a cancelled service cannot be put on a visit ticket")
    void cancelledServiceRejected() {
        cancelledState = "CANCELLED";

        assertThatThrownBy(() -> svc.confirmPayment(visitBody(), null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("cancelled");
        verify(jdbc, never()).queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class));
    }

    @Test
    @DisplayName("only the active services of a part-cancelled visit go on the ticket")
    void partCancelledVisitChargesActiveServicesOnly() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("appointmentIds", List.of(A1));   // A2 was cancelled, the till leaves it out
        body.put("items", List.of(line(5, A1)));
        body.put("payments", List.of(Map.of("method", "CASH", "amount", 20)));

        svc.confirmPayment(body, null);

        verify(jdbc, times(1)).update(contains("INSERT INTO sale_items"), any(Object[].class));
        verify(jdbc).update(contains("payment_status = 'PAID', status = 'COMPLETED'"), any(), eq(11L), eq(1));
        verify(jdbc, never()).update(contains("payment_status = 'PAID', status = 'COMPLETED'"), any(), eq(12L), eq(1));
    }

    @Test
    @DisplayName("the old single appointmentId still works, and is united (not doubled) with appointmentIds")
    void singleIdBackCompat() {
        Map<String, Object> single = new HashMap<>();
        single.put("businessId", 1);
        single.put("appointmentId", A1);
        single.put("items", List.of(line(5, A1)));
        single.put("payments", List.of(Map.of("method", "CASH", "amount", 20)));
        svc.confirmPayment(single, null);
        verify(jdbc, times(1)).update(contains("INSERT INTO sale_appointments"), eq(42L), eq(11L));
        verify(jdbc, times(1)).update(contains("payment_status = 'PAID', status = 'COMPLETED'"), any(), eq(11L), eq(1));

        Map<String, Object> both = visitBody();
        both.put("appointmentId", A1);   // already in appointmentIds
        svc.confirmPayment(both, null);
        verify(jdbc, times(2)).update(contains("INSERT INTO sale_appointments"), eq(42L), eq(11L));
        verify(jdbc, times(1)).update(contains("INSERT INTO sale_appointments"), eq(42L), eq(12L));
    }
}
