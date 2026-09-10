package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.catalog.api.ProductApi;
import com.booksy.platform.web.IdempotencyGuard;
import com.booksy.platform.web.PageBounds;
import com.booksy.staff.api.StaffDirectoryApi;

/**
 * #39: GET /api/sales (list) returned items:[] on every row because the list query
 * selected only sales columns and never joined sale_items. After the fix the list
 * JOINs sale_items the same way getById does, so each sale carries its line items.
 */
class SalesServiceListItemsTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final IdempotencyGuard idem = mock(IdempotencyGuard.class);
    private final RefundService refunds = mock(RefundService.class);
    private final WalkInAppointmentLinker linker = mock(WalkInAppointmentLinker.class);
    private final ProductApi productApi = mock(ProductApi.class);
    private final StaffDirectoryApi staffDirectory = mock(StaffDirectoryApi.class);
    private final SalesService svc = new SalesService(jdbc, idem, refunds, linker, productApi, staffDirectory, mock(com.booksy.payment.api.CommissionApi.class),
            new com.booksy.platform.money.TaxService(jdbc));

    @Test
    void listByBusinessJoinsSaleItemsSoEachSalePopulatesItems() {
        // one sale, two line-items: the LEFT JOIN yields one row per item
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(buildRows());

        List<Map<String, Object>> list = svc.listByBusiness(8, null, null, null, PageBounds.of(50, 0));

        assertThat(list).hasSize(1);
        List<Map<String, Object>> items = (List<Map<String, Object>>) list.get(0).get("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).get("serviceName")).isEqualTo("Cut");
        assertThat(items.get(1).get("serviceName")).isEqualTo("Wash");
    }

    private List<Map<String, Object>> buildRows() {
        Map<String, Object> row1 = new HashMap<>();
        row1.put("id", 101L);
        row1.put("bill_id", "b-1");
        row1.put("total", new BigDecimal("100.00"));
        row1.put("item_id", 1L);
        row1.put("service_id", 2L);
        row1.put("item_service_name", "Cut");
        row1.put("service_type", "SERVICE");
        row1.put("quantity", 1);
        row1.put("unit_price", new BigDecimal("60.00"));
        row1.put("total_price", new BigDecimal("60.00"));
        row1.put("duration", 30L);
        row1.put("item_notes", null);
        row1.put("business_id", 8L);
        row1.put("client_id", 1L);
        row1.put("client_name", "A");
        row1.put("client_phone", "123");
        row1.put("client_email", "a@x.com");
        row1.put("sale_date", LocalDate.of(2024, 1, 15));
        row1.put("sale_time", LocalTime.of(10, 0));
        row1.put("subtotal", new BigDecimal("100.00"));
        row1.put("discount_amount", BigDecimal.ZERO);
        row1.put("discount_percent", 0);
        row1.put("tip_amount", BigDecimal.ZERO);
        row1.put("tip_percent", 0);
        row1.put("payment_method", "cash");
        row1.put("payment_amount", new BigDecimal("100.00"));
        row1.put("change_amount", BigDecimal.ZERO);
        row1.put("split_cash_amount", BigDecimal.ZERO);
        row1.put("split_card_amount", BigDecimal.ZERO);
        row1.put("status", "COMPLETED");
        row1.put("notes", null);
        row1.put("bill_number", null);
        row1.put("created_at", Instant.EPOCH);

        Map<String, Object> row2 = new HashMap<>();
        row2.put("id", 101L);
        row2.put("bill_id", "b-1");
        row2.put("total", new BigDecimal("100.00"));
        row2.put("item_id", 2L);
        row2.put("service_id", 3L);
        row2.put("item_service_name", "Wash");
        row2.put("service_type", "SERVICE");
        row2.put("quantity", 1);
        row2.put("unit_price", new BigDecimal("40.00"));
        row2.put("total_price", new BigDecimal("40.00"));
        row2.put("duration", 15L);
        row2.put("item_notes", null);
        row2.put("business_id", 8L);
        row2.put("client_id", 1L);
        row2.put("client_name", "A");
        row2.put("client_phone", "123");
        row2.put("client_email", "a@x.com");
        row2.put("sale_date", LocalDate.of(2024, 1, 15));
        row2.put("sale_time", LocalTime.of(10, 0));
        row2.put("subtotal", new BigDecimal("100.00"));
        row2.put("discount_amount", BigDecimal.ZERO);
        row2.put("discount_percent", 0);
        row2.put("tip_amount", BigDecimal.ZERO);
        row2.put("tip_percent", 0);
        row2.put("payment_method", "cash");
        row2.put("payment_amount", new BigDecimal("100.00"));
        row2.put("change_amount", BigDecimal.ZERO);
        row2.put("split_cash_amount", BigDecimal.ZERO);
        row2.put("split_card_amount", BigDecimal.ZERO);
        row2.put("status", "COMPLETED");
        row2.put("notes", null);
        row2.put("bill_number", null);
        row2.put("created_at", Instant.EPOCH);

        return List.of(row1, row2);
    }
}
