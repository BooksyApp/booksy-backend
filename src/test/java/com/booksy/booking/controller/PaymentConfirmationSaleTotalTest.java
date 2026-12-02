package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** #56: the sale total is computed from catalog prices, not client-supplied unitPrice. */
class PaymentConfirmationSaleTotalTest {

    private JdbcTemplate jdbc;
    private com.booksy.payment.api.CommissionApi commissionApi;
    private PaymentConfirmationController controller;
    private Object[] salesInsertArgs;

    /** Bookings cross the API as their public UUID (V119); this one is internal id 99. */
    private static final String BOOKING_99 = "6f1c2a3b-0000-4000-8000-000000000099";

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        lenient().when(jdbc.queryForList(contains("WHERE public_id"), eq(Long.class), any()))
                .thenReturn(List.of(99L));
        commissionApi = mock(com.booksy.payment.api.CommissionApi.class);
        controller = new PaymentConfirmationController(
                new com.booksy.booking.service.PaymentConfirmationService(jdbc, commissionApi, mock(com.booksy.booking.service.WalkInAppointmentLinker.class),
                        mock(com.booksy.growth.api.PromoApi.class),
                        mock(com.booksy.growth.api.StoredValueApi.class),
                        mock(com.booksy.growth.api.LoyaltyApi.class),
                        new com.booksy.platform.money.TaxService(jdbc),
                        mock(com.booksy.booking.service.ClientBalanceService.class)));

        when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"), eq(BigDecimal.class), eq(5), eq(1)))
                .thenReturn(new BigDecimal("30.00"));

        lenient().when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenAnswer(inv -> {
                    Object[] all = inv.getArguments();
                    // all[0]=sql, all[1]=Long.class, all[2..]=the varargs
                    Object[] varargs = java.util.Arrays.copyOfRange(all, 2, all.length);
                    if (varargs.length == 1 && varargs[0] instanceof Object[] a) {
                        varargs = a; // Mockito may deliver the vararg array as a single element
                    }
                    salesInsertArgs = varargs;
                    return 42L;
                });
    }

    private BigDecimal subtotal() { return (BigDecimal) salesInsertArgs[8]; }
    private BigDecimal discount() { return (BigDecimal) salesInsertArgs[9]; }
    private BigDecimal total() { return (BigDecimal) salesInsertArgs[13]; }

    private static Map<String, Object> item(int serviceId, int qty, Object unitPrice) {
        Map<String, Object> m = new HashMap<>();
        m.put("serviceId", serviceId);
        m.put("quantity", qty);
        m.put("unitPrice", unitPrice);
        return m;
    }

    @Test
    @DisplayName("client unitPrice=0 for a catalog service is ignored — total uses the catalog price")
    void clientZeroPriceIsIgnored() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("items", List.of(item(5, 1, 0)));
        controller.confirmPayment(body, null);

        assertThat(subtotal()).isEqualByComparingTo("30.00");
        assertThat(total()).isEqualByComparingTo("30.00");
    }

    @Test
    @DisplayName("a discount larger than the subtotal is clamped (total never negative)")
    void discountClampedToSubtotal() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("discountAmount", 999);
        body.put("items", List.of(item(5, 1, 30)));
        controller.confirmPayment(body, null);

        assertThat(discount()).isEqualByComparingTo("30.00");
        assertThat(total()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("quantity multiplies the catalog price")
    void quantityMultiplies() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("items", List.of(item(5, 3, 1)));
        controller.confirmPayment(body, null);

        assertThat(total()).isEqualByComparingTo("90.00");
    }

    @Test
    @DisplayName("#262: confirming payment for an already-PAID appointment is a 409")
    void alreadyPaidAppointmentIsRejected() {
        when(jdbc.query(contains("SELECT business_id FROM appointments"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(1);
        when(jdbc.query(contains("SELECT payment_status FROM appointments"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any(), any()))
                .thenReturn("PAID");
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("appointmentId", BOOKING_99);
        body.put("items", List.of(item(5, 1, 1)));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.confirmPayment(body, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("already paid");
    }

    @Test
    void anotherSalonsBookingCannotBeRungUp() {
        // Booking 99 belongs to salon 3; salon 1 tries to take payment for it.
        when(jdbc.query(contains("SELECT business_id FROM appointments"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(3);
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("appointmentId", BOOKING_99);
        body.put("items", List.of(item(5, 1, 1)));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.confirmPayment(body, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void aVisitThatHasNotHappenedYetCannotBeCheckedOut() {
        // Booking 99 is salon 1's, but it is next week: checking it out would mark it
        // COMPLETED before the customer has been. The salon reschedules or cancels instead.
        when(jdbc.query(contains("SELECT business_id FROM appointments"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(1);
        when(jdbc.query(contains("SELECT appointment_date FROM appointments"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(java.time.LocalDate.now().plusDays(7));
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("appointmentId", BOOKING_99);
        body.put("items", List.of(item(5, 1, 1)));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> controller.confirmPayment(body, null))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("409")
                .hasMessageContaining("reschedule or cancel");
    }

    @Test
    @DisplayName("a FROM / RANGE service is sold at the price the salon entered, not the minimum")
    void variablePriceServiceTakesTheEnteredFinalPrice() {
        when(jdbc.query(contains("SELECT price_type FROM services"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(5), eq(1)))
                .thenReturn("RANGE");
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("items", List.of(item(5, 1, 45)));
        controller.confirmPayment(body, null);

        assertThat(subtotal()).isEqualByComparingTo("45.00");
        assertThat(total()).isEqualByComparingTo("45.00");
    }

    @Test
    @DisplayName("a FROM service with no entered price falls back to its minimum")
    void variablePriceWithoutAnEnteredPriceUsesTheMinimum() {
        when(jdbc.query(contains("SELECT price_type FROM services"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), eq(5), eq(1)))
                .thenReturn("FROM");
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("items", List.of(item(5, 1, null)));
        controller.confirmPayment(body, null);

        assertThat(total()).isEqualByComparingTo("30.00");
    }
}
