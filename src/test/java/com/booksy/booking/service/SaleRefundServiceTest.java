package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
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

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.api.ProductApi;
import com.booksy.platform.audit.AuditLogService;

/**
 * FG-W6-08 / SEC-01: the refund actor is the verified caller, never a staff id from the body.
 * Only the salon owner or a manager of that salon may refund it.
 */
class SaleRefundServiceTest {

    private static final long SALE = 5L;
    private static final long SALON = 9L;
    private static final long OWNER_USER = 99L;

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ProductApi products = mock(ProductApi.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final SaleRefundService svc = new SaleRefundService(jdbc, products, audit);

    private static final SaleRefundService.RefundRequest CASH_REFUND =
            new SaleRefundService.RefundRequest(null, new BigDecimal("25.00"), "CASH", "changed mind");

    private void completedSale() {
        Map<String, Object> sale = new HashMap<>();
        sale.put("id", SALE);
        sale.put("business_id", SALON);
        sale.put("status", "COMPLETED");
        sale.put("total", new BigDecimal("100.00"));
        sale.put("subtotal", new BigDecimal("100.00"));
        sale.put("tip_amount", BigDecimal.ZERO);
        sale.put("appointment_id", null);
        when(jdbc.queryForList(contains("FROM sales WHERE id = ? FOR UPDATE"), eq(SALE)))
                .thenReturn(List.of(sale));
        when(jdbc.queryForObject(contains("SUM(-amount)"), eq(BigDecimal.class), eq(SALE)))
                .thenReturn(BigDecimal.ZERO);
    }

    private void salonOwnedBy(long userId) {
        when(jdbc.queryForList(contains("FROM businesses WHERE id = ?"), eq(SALON)))
                .thenReturn(List.of(Map.of("owner_id", userId)));
    }

    /** The caller's active staff row in {@code SALON}, with the role it carries. */
    private void staffRow(long callerUserId, long staffId, String roleTier, boolean isOwnerRole, String roleName) {
        Map<String, Object> row = new HashMap<>();
        row.put("id", staffId);
        row.put("role", roleTier);
        row.put("is_owner", isOwnerRole);
        row.put("name", roleName);
        when(jdbc.queryForList(contains("FROM staff s"), eq(SALON), eq(callerUserId))).thenReturn(List.of(row));
    }

    private static void assertForbidden(Runnable call) {
        assertThatThrownBy(call::run)
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(e -> assertThat(((ResponseStatusException) e).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN));
    }

    @Test
    void staffWithoutAManagerRoleIsForbiddenEvenWhenTheBodyNamesAManager() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        staffRow(20L, 11L, "STAFF", false, "staff");

        assertForbidden(() -> svc.refund(SALE, 20L, CASH_REFUND));
        verify(jdbc, never()).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                any(), any(), any(), any(), any(), any());
    }

    @Test
    void tokenFromAnotherSalonIsForbidden() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        // The caller manages a different salon; nothing in this salon matches their user id.
        when(jdbc.queryForList(contains("FROM staff s"), eq(SALON), eq(30L))).thenReturn(List.of());

        assertForbidden(() -> svc.refund(SALE, 30L, CASH_REFUND));
        verify(jdbc, never()).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                any(), any(), any(), any(), any(), any());
    }

    @Test
    void missingIdentityIsForbidden() {
        completedSale();
        salonOwnedBy(OWNER_USER);

        assertForbidden(() -> svc.refund(SALE, null, CASH_REFUND));
    }

    @Test
    void managerOfTheSalonRefundsAndTheirStaffIdIsStored() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        staffRow(40L, 12L, "MANAGER", false, "manager");
        when(jdbc.queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                any(), any(), any(), any(), any(), any())).thenReturn(7L);

        Map<String, Object> out = svc.refund(SALE, 40L, CASH_REFUND);

        assertThat(out).containsEntry("method", "CASH").containsEntry("saleStatus", "COMPLETED");
        verify(jdbc).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                eq(SALON), eq(SALE), eq(new BigDecimal("25.00")), eq("CASH"), eq("changed mind"), eq(12L));
    }

    @Test
    void salonOwnerAccountRefundsWithoutAStaffRow() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        when(jdbc.queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                any(), any(), any(), any(), any(), any())).thenReturn(8L);

        svc.refund(SALE, OWNER_USER, CASH_REFUND);

        verify(jdbc).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                eq(SALON), eq(SALE), eq(new BigDecimal("25.00")), eq("CASH"), eq("changed mind"), eq((Long) null));
    }
}
