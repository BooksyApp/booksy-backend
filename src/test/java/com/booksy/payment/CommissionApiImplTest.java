package com.booksy.payment;

import com.booksy.payment.api.CommissionApi;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #59: sold lines produce commissions rows per the active rules. */
class CommissionApiImplTest {

    private JdbcTemplate jdbc;
    private CommissionApiImpl api;
    private Object[] insertArgs;

    @BeforeEach
    void setUp() {
        jdbc = mock(JdbcTemplate.class);
        api = new CommissionApiImpl(jdbc);
        org.mockito.Mockito.lenient().when(jdbc.update(contains("INSERT INTO commissions"), any(Object[].class)))
                .thenAnswer(inv -> {
                    Object[] all = inv.getArguments();
                    Object[] v = java.util.Arrays.copyOfRange(all, 1, all.length);
                    insertArgs = (v.length == 1 && v[0] instanceof Object[] a) ? a : v;
                    return 1;
                });
    }

    private static Map<String, Object> rule(Long staffId, Long serviceId, String type, String value) {
        return Map.of(
                "staff_id", staffId == null ? Map.of() : staffId, // placeholder; overwritten below
                "service_id", serviceId == null ? "" : serviceId,
                "type", type, "value", new BigDecimal(value), "category", "SERVICES");
    }

    @Test
    @DisplayName("a 10% staff rule on a $30 line writes a $3.00 PENDING commission")
    void percentageRule() {
        java.util.HashMap<String, Object> r = new java.util.HashMap<>();
        r.put("staff_id", 7L); r.put("service_id", null); r.put("type", "PERCENTAGE");
        r.put("value", new BigDecimal("10")); r.put("category", "SERVICES");
        when(jdbc.queryForList(contains("FROM commission_rules"), eq(1L), eq(7L), any(), any()))
                .thenReturn(List.of(r));

        int n = api.recordSaleCommissions(1L, 99L, null,
                List.of(new CommissionApi.SaleLine(7L, 3L, "SERVICES", new BigDecimal("30.00"))));

        assertThat(n).isEqualTo(1);
        // args: business_id, staff_id, appt, service_id, sale_id, category, sale_amount, commission_amount
        assertThat((BigDecimal) insertArgs[7]).isEqualByComparingTo("3.00");
    }

    @Test
    @DisplayName("a FIXED rule writes its flat value")
    void fixedRule() {
        java.util.HashMap<String, Object> r = new java.util.HashMap<>();
        r.put("staff_id", 7L); r.put("service_id", 3L); r.put("type", "FIXED");
        r.put("value", new BigDecimal("12.50")); r.put("category", "SERVICES");
        when(jdbc.queryForList(contains("FROM commission_rules"), eq(1L), eq(7L), any(), any()))
                .thenReturn(List.of(r));

        api.recordSaleCommissions(1L, 99L, null,
                List.of(new CommissionApi.SaleLine(7L, 3L, "SERVICES", new BigDecimal("80.00"))));

        assertThat((BigDecimal) insertArgs[7]).isEqualByComparingTo("12.50");
    }

    @Test
    @DisplayName("no matching rule → no commission row, no throw")
    void noRule() {
        when(jdbc.queryForList(contains("FROM commission_rules"), anyLong(), any(), any(), any()))
                .thenReturn(List.of());

        int n = api.recordSaleCommissions(1L, 99L, null,
                List.of(new CommissionApi.SaleLine(7L, 3L, "SERVICES", new BigDecimal("30.00"))));

        assertThat(n).isZero();
        verify(jdbc, never()).update(contains("INSERT INTO commissions"), any(Object[].class));
    }

    @Test
    @DisplayName("a line with no staff or non-positive amount is skipped")
    void skipsInvalidLines() {
        int n = api.recordSaleCommissions(1L, 99L, null, List.of(
                new CommissionApi.SaleLine(null, 3L, "SERVICES", new BigDecimal("30.00")),
                new CommissionApi.SaleLine(7L, 3L, "SERVICES", BigDecimal.ZERO)));
        assertThat(n).isZero();
    }
}
