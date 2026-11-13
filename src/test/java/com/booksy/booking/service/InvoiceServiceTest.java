package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** #294: invoice assembly — line items, computed tax, currency, invoice number. */
class InvoiceServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final InvoiceService svc = new InvoiceService(jdbc);

    private static Map<String, Object> saleRow(Object itemId) {
        Map<String, Object> m = new java.util.HashMap<>();
        m.put("id", 7L);
        m.put("business_id", 3L);
        m.put("client_name", "Casey");
        m.put("client_email", "c@x.test");
        m.put("client_phone", "555");
        m.put("sale_date", "2026-06-01");
        m.put("sale_time", "10:00");
        m.put("subtotal", new BigDecimal("100.00"));
        m.put("discount_amount", new BigDecimal("10.00"));
        m.put("tip_amount", new BigDecimal("5.00"));
        m.put("total", new BigDecimal("95.00"));
        m.put("payment_method", "CASH");
        m.put("status", "COMPLETED");
        m.put("bill_number", null);
        m.put("created_at", "2026-06-01T10:00:00");
        m.put("item_id", itemId);
        m.put("service_name", "Cut");
        m.put("service_type", "SERVICE");
        m.put("quantity", 2);
        m.put("unit_price", new BigDecimal("50.00"));
        m.put("total_price", new BigDecimal("100.00"));
        return m;
    }

    @Test
    void assemblesInvoiceWithComputedTaxAndNumber() {
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(7L)))
                .thenReturn(List.of(saleRow(1L)));
        Map<String, Object> bizRow = new java.util.HashMap<>();
        bizRow.put("id", 3L);
        bizRow.put("name", "Salon");
        bizRow.put("address", "1 St");
        bizRow.put("phone", "555");
        bizRow.put("currency", "EUR");
        bizRow.put("tax_rate", new BigDecimal("20.0000")); // a PERCENT since V104
        when(jdbc.queryForMap(contains("FROM businesses"), eq(3L))).thenReturn(bizRow);

        Map<String, Object> inv = svc.forSale(7L);

        assertThat(inv).containsEntry("invoiceNumber", "INV-3-7").containsEntry("currency", "EUR");
        assertThat((List<?>) inv.get("lineItems")).hasSize(1);
        // taxable = 100 - 10 = 90 ; tax = 90 * 0.20 = 18.00
        assertThat(inv.get("tax")).isEqualTo(new BigDecimal("18.00"));
        assertThat(inv.get("total")).isEqualTo(new BigDecimal("95.00"));
        assertThat(((Map<?, ?>) inv.get("business")).get("name")).isEqualTo("Salon");
    }

    @Test
    void missingSaleIs404() {
        when(jdbc.queryForList(anyString(), eq(999L))).thenReturn(List.of());
        assertThatThrownBy(() -> svc.forSale(999L))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("404");
    }

    @Test
    void noTaxRateYieldsZeroTax() {
        when(jdbc.queryForList(anyString(), eq(7L))).thenReturn(List.of(saleRow(1L)));
        Map<String, Object> bizRow = new java.util.HashMap<>();
        bizRow.put("id", 3L);
        bizRow.put("name", "Salon");
        bizRow.put("currency", "USD");
        bizRow.put("tax_rate", BigDecimal.ZERO);
        when(jdbc.queryForMap(anyString(), eq(3L))).thenReturn(bizRow);

        assertThat(svc.forSale(7L).get("tax")).isEqualTo(new BigDecimal("0.00"));
    }
}
