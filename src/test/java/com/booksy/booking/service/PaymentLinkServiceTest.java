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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** FG-W6-04: the link amount is the server's, a link cannot be made without Stripe or for a paid/cancelled booking. */
class PaymentLinkServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final PaymentLinkService svc = new PaymentLinkService(jdbc, payments, "https://getbooqi.tech/");

    private Map<String, Object> appt(String price, boolean depositPaid, String deposit, String payStatus, String status) {
        Map<String, Object> m = new HashMap<>();
        m.put("business_id", 9L);
        m.put("price", new BigDecimal(price));
        m.put("deposit_paid", depositPaid);
        m.put("deposit_amount", new BigDecimal(deposit));
        m.put("payment_status", payStatus);
        m.put("status", status);
        m.put("client_email", "c@x.az");
        return m;
    }

    @Test
    @DisplayName("amount due is the price minus a deposit already paid, never negative")
    void amountDue() {
        assertThat(svc.amountDue(appt("100.00", true, "30.00", "PENDING", "CONFIRMED"))).isEqualByComparingTo("70.00");
        assertThat(svc.amountDue(appt("100.00", false, "30.00", "PENDING", "CONFIRMED"))).isEqualByComparingTo("100.00");
        assertThat(svc.amountDue(appt("20.00", true, "30.00", "PENDING", "CONFIRMED"))).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("no Stripe keys: no link is made")
    void refusedWhenStripeOff() {
        when(payments.isOnlineEnabled()).thenReturn(false);
        assertThatThrownBy(() -> svc.createForBooking(5L)).isInstanceOf(ResponseStatusException.class);
        verify(jdbc, never()).queryForMap(contains("INSERT INTO payment_links"), any(Object[].class));
    }

    @Test
    @DisplayName("a paid or cancelled booking cannot be paid again through a link")
    void refusedForPaidBooking() {
        when(payments.isOnlineEnabled()).thenReturn(true);
        when(jdbc.queryForList(contains("FROM appointments WHERE id = ?"), eq(5L)))
                .thenReturn(List.of(appt("50.00", false, "0", "PAID", "CONFIRMED")));
        assertThatThrownBy(() -> svc.createForBooking(5L)).isInstanceOf(ResponseStatusException.class);

        when(jdbc.queryForList(contains("FROM appointments WHERE id = ?"), eq(6L)))
                .thenReturn(List.of(appt("50.00", false, "0", "PENDING", "CANCELLED")));
        assertThatThrownBy(() -> svc.createForBooking(6L)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    @DisplayName("checkout recomputes the amount on the server and carries the link id for the webhook")
    void checkoutUsesServerAmount() {
        UUID id = UUID.randomUUID();
        when(payments.isOnlineEnabled()).thenReturn(true);
        Map<String, Object> link = new HashMap<>();
        link.put("appointment_id", 5L);
        link.put("amount", new BigDecimal("999.00"));   // stale/forged value must be ignored
        link.put("currency", "AZN");
        link.put("status", "OPEN");
        link.put("expires_at", java.sql.Timestamp.from(java.time.Instant.now().plusSeconds(3600)));
        when(jdbc.queryForList(contains("FROM payment_links WHERE public_id"), eq(id))).thenReturn(List.of(link));
        when(jdbc.queryForList(contains("FROM appointments WHERE id = ?"), eq(5L)))
                .thenReturn(List.of(appt("80.00", true, "20.00", "PENDING", "CONFIRMED")));
        when(jdbc.queryForObject(contains("currency FROM businesses"), eq(String.class), anyLong())).thenReturn("AZN");
        when(payments.createCheckoutSession(eq(5L), eq(9L), eq(new BigDecimal("60.00")), eq("azn"), any(), any(),
                any(), eq("paylink"), any(), eq(Map.of("paymentLinkId", id.toString())))).thenReturn("https://stripe/c");

        assertThat(svc.checkout(id)).containsEntry("checkoutUrl", "https://stripe/c");
    }
}
