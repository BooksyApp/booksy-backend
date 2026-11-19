package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.payment.api.CommissionApi;

/**
 * #34: commissions were recorded on the gross (pre-discount) line amounts — a 100
 * sale with a 20 discount wrote a commission on 100. The commissionable base must
 * be the net amount the client actually paid, shared pro-rata across lines.
 */
class PaymentConfirmationCommissionBaseTest {

    private JdbcTemplate jdbc;
    private CommissionApi commissionApi;
    private PaymentConfirmationController controller;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        commissionApi = mock(CommissionApi.class);
        controller = new PaymentConfirmationController(
                new com.booksy.booking.service.PaymentConfirmationService(jdbc, commissionApi, mock(com.booksy.booking.service.WalkInAppointmentLinker.class),
                        mock(com.booksy.growth.api.PromoApi.class),
                        mock(com.booksy.growth.api.StoredValueApi.class),
                        mock(com.booksy.growth.api.LoyaltyApi.class),
                        new com.booksy.platform.money.TaxService(jdbc),
                        mock(com.booksy.booking.service.ClientBalanceService.class)));

        // catalog price for service 5 in business 1
        when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"), eq(BigDecimal.class), eq(5), eq(1)))
                .thenReturn(new BigDecimal("100.00"));

        // Staff 7 is salon 1's (the sale's staff must belong to the salon taking the money).
        when(jdbc.query(contains("SELECT business_id FROM staff"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(1);
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(42L);
    }

    @SuppressWarnings("unchecked")
    private List<CommissionApi.SaleLine> recordedLines() {
        ArgumentCaptor<List<CommissionApi.SaleLine>> captor = ArgumentCaptor.forClass(List.class);
        verify(commissionApi).recordSaleCommissions(eq(1L), eq(42L), isNull(), captor.capture());
        return captor.getValue();
    }

    private static Map<String, Object> item(int serviceId, int qty, Object unitPrice) {
        Map<String, Object> m = new HashMap<>();
        m.put("serviceId", serviceId);
        m.put("quantity", qty);
        m.put("unitPrice", unitPrice);
        return m;
    }

    @Test
    @DisplayName("#34: a 20 discount on a 100 sale records the commission base as 80, not 100")
    void commissionBaseIsNetOfDiscount() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("staffId", 7);
        body.put("discountAmount", 20);
        body.put("items", List.of(item(5, 1, 100)));
        controller.confirmPayment(body, null);

        List<CommissionApi.SaleLine> lines = recordedLines();
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).saleAmount()).isEqualByComparingTo("80.00");
    }

    @Test
    @DisplayName("#34: without a discount the commission base is the full line amount")
    void noDiscountKeepsFullBase() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("staffId", 7);
        body.put("items", List.of(item(5, 1, 1)));
        controller.confirmPayment(body, null);

        List<CommissionApi.SaleLine> lines = recordedLines();
        assertThat(lines.get(0).saleAmount()).isEqualByComparingTo("100.00");
    }

    @Test
    @DisplayName("#34: a discount across two lines is split pro-rata, residue on the last line")
    void multiLineProRata() {
        when(jdbc.queryForObject(contains("FROM services WHERE id = ? AND business_id = ?"), eq(BigDecimal.class), eq(6), eq(1)))
                .thenReturn(new BigDecimal("50.00"));
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("staffId", 7);
        body.put("discountAmount", 30);
        body.put("items", List.of(item(5, 1, 100), item(6, 1, 50)));
        controller.confirmPayment(body, null);

        List<CommissionApi.SaleLine> lines = recordedLines();
        assertThat(lines).hasSize(2);
        // 100/150 and 50/150 shares of the 120 net total
        assertThat(lines.get(0).saleAmount()).isEqualByComparingTo("80.00");
        assertThat(lines.get(1).saleAmount()).isEqualByComparingTo("40.00");
    }

    @Test
    @DisplayName("#34: a tip is not commissionable — 100 sale, 20 discount, 10 tip bases on 80")
    void tipIsNotPartOfTheCommissionBase() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("staffId", 7);
        body.put("discountAmount", 20);
        body.put("tipAmount", 10);
        body.put("items", List.of(item(5, 1, 100)));
        controller.confirmPayment(body, null);

        // The pro-rata scaling used `total`, which is subtotal - discount + tip, so this
        // produced 90.00: the tip was credited as commissionable revenue. A tip belongs
        // to the staff member directly and is never a commission base.
        List<CommissionApi.SaleLine> lines = recordedLines();
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).saleAmount()).isEqualByComparingTo("80.00");
    }

    @Test
    @DisplayName("#34: a tip with no discount still bases on the gross line amount")
    void tipWithoutDiscountKeepsGrossBase() {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", 1);
        body.put("staffId", 7);
        body.put("tipAmount", 15);
        body.put("items", List.of(item(5, 1, 100)));
        controller.confirmPayment(body, null);

        List<CommissionApi.SaleLine> lines = recordedLines();
        assertThat(lines).hasSize(1);
        assertThat(lines.get(0).saleAmount()).isEqualByComparingTo("100.00");
    }
}
