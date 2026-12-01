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
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.api.ProductApi;
import com.booksy.growth.api.StoredValueApi;
import com.booksy.payment.api.CommissionApi;
import com.booksy.platform.audit.AuditLogService;

/**
 * FG-W6-08 / SEC-01: the refund actor is the verified caller, never a staff id from the body.
 * Only the salon owner or a manager of that salon may refund it. Cash and gift card refunds
 * reach the drawer and the card; the commission for the refunded lines is reversed.
 */
class SaleRefundServiceTest {

    private static final long SALE = 5L;
    private static final long SALON = 9L;
    private static final long OWNER_USER = 99L;

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ProductApi products = mock(ProductApi.class);
    private final AuditLogService audit = mock(AuditLogService.class);
    private final StoredValueApi storedValue = mock(StoredValueApi.class);
    private final CommissionApi commissions = mock(CommissionApi.class);
    private final com.booksy.platform.ids.api.PublicIds publicIds = mock(com.booksy.platform.ids.api.PublicIds.class);
    private final PaymentService payments = mock(PaymentService.class);
    private final SaleRefundService svc = new SaleRefundService(jdbc, products, audit, storedValue, commissions, publicIds,
            payments);

    private static SaleRefundService.RefundRequest cashRefund() {
        return new SaleRefundService.RefundRequest(null, new BigDecimal("25.00"), "CASH", "changed mind", null);
    }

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
        // ROLES-2026-12: the seeded Manager holds REFUNDS; the plain staff role does not.
        row.put("can_refund", "manager".equals(roleName));
        when(jdbc.queryForList(contains("FROM staff s"), eq(SALON), eq(callerUserId))).thenReturn(List.of(row));
    }

    private void refundRowId(long id) {
        when(jdbc.queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                any(), any(), any(), any(), any(), any(), any())).thenReturn(id);
    }

    private void verifyNoRefundRow() {
        verify(jdbc, never()).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                any(), any(), any(), any(), any(), any(), any());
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

        assertForbidden(() -> svc.refund(SALE, 20L, cashRefund()));
        verifyNoRefundRow();
    }

    @Test
    void tokenFromAnotherSalonIsForbidden() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        // The caller manages a different salon; nothing in this salon matches their user id.
        when(jdbc.queryForList(contains("FROM staff s"), eq(SALON), eq(30L))).thenReturn(List.of());

        assertForbidden(() -> svc.refund(SALE, 30L, cashRefund()));
        verifyNoRefundRow();
    }

    @Test
    void missingIdentityIsForbidden() {
        completedSale();
        salonOwnedBy(OWNER_USER);

        assertForbidden(() -> svc.refund(SALE, null, cashRefund()));
    }

    @Test
    void managerOfTheSalonRefundsAndTheirStaffIdIsStored() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        staffRow(40L, 12L, "MANAGER", false, "manager");
        refundRowId(7L);

        Map<String, Object> out = svc.refund(SALE, 40L, cashRefund());

        assertThat(out).containsEntry("method", "CASH").containsEntry("saleStatus", "COMPLETED");
        verify(jdbc).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                eq(SALON), eq(SALE), eq(new BigDecimal("25.00")), eq("CASH"), eq("changed mind"), eq(12L), eq((String) null));
    }

    @Test
    void salonOwnerAccountRefundsWithoutAStaffRow() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        refundRowId(8L);

        svc.refund(SALE, OWNER_USER, cashRefund());

        verify(jdbc).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                eq(SALON), eq(SALE), eq(new BigDecimal("25.00")), eq("CASH"), eq("changed mind"), eq((Long) null), eq((String) null));
    }

    @Test
    void cashRefundComesOutOfTheOpenDrawer() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        staffRow(40L, 12L, "MANAGER", false, "manager");
        refundRowId(7L);
        when(jdbc.query(contains("cash_drawer_sessions"), any(ResultSetExtractor.class), eq(SALON)))
                .thenReturn(31L);

        svc.refund(SALE, 40L, cashRefund());

        verify(jdbc).update(contains("INSERT INTO cash_drawer_movements"), eq(31L), eq(SALON),
                eq(new BigDecimal("25.00")), eq("Refund #7"), eq(12L));
    }

    @Test
    void giftCardRefundPutsTheValueBackOnTheCardOfTheSalon() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        staffRow(40L, 12L, "MANAGER", false, "manager");
        refundRowId(9L);
        when(jdbc.queryForList(contains("method = 'GIFT_CARD'"), eq(String.class), eq(SALE)))
                .thenReturn(List.of("GC-ABC123"));
        SaleRefundService.RefundRequest giftCard =
                new SaleRefundService.RefundRequest(null, new BigDecimal("25.00"), "GIFT_CARD", "returned", null);

        svc.refund(SALE, 40L, giftCard);

        verify(storedValue).refundGiftCard(SALON, "GC-ABC123", new BigDecimal("25.00"));
        verify(jdbc, never()).update(contains("INSERT INTO cash_drawer_movements"), any(Object[].class));
    }

    @Test
    void refundReversesTheCommissionForTheRefundedServiceLines() {
        completedSale();
        salonOwnedBy(OWNER_USER);
        staffRow(40L, 12L, "MANAGER", false, "manager");
        refundRowId(10L);
        Map<String, Object> item = new HashMap<>();
        item.put("id", 77L);
        item.put("service_type", "SERVICE");
        item.put("service_id", 3L);
        item.put("quantity", 2);
        item.put("unit_price", new BigDecimal("50.00"));
        when(jdbc.queryForList(contains("FROM sale_items WHERE id = ? AND sale_id = ?"), eq(77L), eq(SALE)))
                .thenReturn(List.of(item));
        when(jdbc.queryForObject(contains("FROM sale_refund_lines"), eq(Long.class), eq(77L))).thenReturn(0L);
        when(jdbc.queryForObject(contains("FROM sale_items WHERE sale_id = ? AND service_id = ?"), eq(Long.class),
                eq(SALE), eq(3L))).thenReturn(2L);
        SaleRefundService.RefundRequest oneOfTwo = new SaleRefundService.RefundRequest(
                List.of(new SaleRefundService.LineRequest(77L, 1)), null, "CARD_TERMINAL", "one was wrong", null);

        svc.refund(SALE, 40L, oneOfTwo);

        verify(commissions).reverseSaleCommissions(eq(SALON), eq(SALE), eq(List.of(
                new CommissionApi.Reversal(3L, new BigDecimal("0.500000")))));
    }

    @Test
    @org.junit.jupiter.api.DisplayName("FG-W6-08: a sale paid online is refunded through the Stripe Refund API, recorded as ONLINE")
    void onlineSaleGoesBackThroughStripe() {
        completedSale();
        Map<String, Object> sale = new HashMap<>();
        sale.put("id", SALE); sale.put("business_id", SALON); sale.put("status", "COMPLETED");
        sale.put("total", new BigDecimal("100.00")); sale.put("subtotal", new BigDecimal("100.00"));
        sale.put("tip_amount", BigDecimal.ZERO); sale.put("appointment_id", 41L);
        when(jdbc.queryForList(contains("FROM sales WHERE id = ? FOR UPDATE"), eq(SALE))).thenReturn(List.of(sale));
        when(jdbc.queryForList(contains("stripe_payment_intent FROM appointments"), eq(String.class), eq(41L)))
                .thenReturn(List.of("pi_online"));
        when(payments.refund(eq("pi_online"), eq(new BigDecimal("25.00")), eq("changed mind"), any())).thenReturn("re_77");
        salonOwnedBy(OWNER_USER);
        refundRowId(8L);

        Map<String, Object> out = svc.refund(SALE, OWNER_USER, cashRefund());

        assertThat(out).containsEntry("method", "ONLINE");
        verify(jdbc).queryForObject(contains("INSERT INTO sale_refunds"), eq(Long.class),
                eq(SALON), eq(SALE), eq(new BigDecimal("25.00")), eq("ONLINE"), eq("changed mind"), any(), eq("re_77"));
    }
}
