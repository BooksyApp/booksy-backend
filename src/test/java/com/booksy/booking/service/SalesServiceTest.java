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
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.SaleItemRequest;
import com.booksy.booking.dto.SaleRequest;
import com.booksy.catalog.api.ProductApi;
import com.booksy.platform.web.IdempotencyGuard;
import com.booksy.staff.api.StaffDirectoryApi;

/** #72: SalesService — the logic lifted out of SalesController. */
class SalesServiceTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final IdempotencyGuard idem = mock(IdempotencyGuard.class);
    private final RefundService refunds = mock(RefundService.class);
    private final WalkInAppointmentLinker appointmentLinker = mock(WalkInAppointmentLinker.class);
    private final ProductApi productApi = mock(ProductApi.class);
    private final StaffDirectoryApi staffDirectory = mock(StaffDirectoryApi.class);
    private final SalesService svc = new SalesService(jdbc, idem, refunds, appointmentLinker, productApi,
            staffDirectory, mock(com.booksy.payment.api.CommissionApi.class),
            new com.booksy.platform.money.TaxService(jdbc));

    private static SaleItemRequest item(String name, String unit, int qty) {
        return new SaleItemRequest(null, name, null, qty, new BigDecimal(unit), null, null);
    }

    private static SaleRequest sale(BigDecimal subtotal, BigDecimal discount, String method,
                                    BigDecimal splitCash, BigDecimal splitCard, List<SaleItemRequest> items) {
        return new SaleRequest(1, null, null, null, "C", null, null, null, null,
                subtotal, discount, null, null, null, null, null, splitCash, splitCard, method, null,
                null, null, items);
    }

    @Test
    void missingBusinessIdIs400() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        SaleRequest r = new SaleRequest(0, null, null, null, null, null, null, null, null,
                null, null, null, null, null, null, null, null, null, "CASH", null, null, null, List.of());
        assertThatThrownBy(() -> svc.create(r, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("400");
    }

    @Test
    void subtotalMismatchIs400() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        SaleRequest r = sale(new BigDecimal("99.00"), null, "CASH", null, null,
                List.of(item("Cut", "30.00", 1)));   // items sum 30.00, claimed 99.00
        assertThatThrownBy(() -> svc.create(r, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("does not match items sum");
    }

    @Test
    void discountOverSubtotalIs400() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        SaleRequest r = sale(null, new BigDecimal("50.00"), "CASH", null, null,
                List.of(item("Cut", "30.00", 1)));   // discount 50 > subtotal 30
        assertThatThrownBy(() -> svc.create(r, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("cannot exceed subtotal");
    }

    @Test
    void splitAmountsMustSumToTotal() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        SaleRequest r = sale(null, null, "SPLIT", new BigDecimal("10.00"), new BigDecimal("5.00"),
                List.of(item("Cut", "30.00", 1)));   // total 30, split sums 15
        assertThatThrownBy(() -> svc.create(r, null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("must sum to total");
    }

    @Test
    void happyPathInsertsSaleAndItemsAndRecordsIdempotency() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class))).thenReturn(42L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(42L)))
                .thenReturn(List.of(Map.of("id", 42L, "total", new BigDecimal("50.00"))));

        SaleRequest r = sale(new BigDecimal("50.00"), null, "CASH", null, null,
                List.of(item("Cut", "30.00", 1), item("Wash", "20.00", 1)));

        Map<String, Object> out = svc.create(r, "key-1");

        assertThat(out).containsEntry("id", 42L);
        verify(idem).record("sale", "key-1", 42L);
        verify(jdbc).batchUpdate(contains("INSERT INTO sale_items"), any(List.class));
    }

    @Test
    void walkInSaleWithNoAppointmentIdCreatesALinkedAppointment() {
        // #458: a walk-in Quick Sale (no appointmentId from the client) must get a
        // lightweight linked `appointments` row so analytics — which reads
        // `appointments` exclusively — sees this revenue. Delegated to
        // WalkInAppointmentLinker's own REQUIRES_NEW transaction (see its javadoc) —
        // SalesService just needs to thread the returned id through.
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(appointmentLinker.tryCreateLinkedAppointment(eq(1), any(), any(), any(), any(), any()))
                .thenReturn(99L);
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(42L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(42L)))
                .thenReturn(List.of(Map.of("id", 42L, "total", new BigDecimal("30.00"))));

        SaleRequest r = sale(new BigDecimal("30.00"), null, "CASH", null, null,
                List.of(item("Cut", "30.00", 1)));
        svc.create(r, "key-2");

        // The appointment id returned by the linker must flow into the sales
        // INSERT's appointment_id column, not stay null.
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForObject(eq("INSERT INTO sales (business_id, staff_id, client_id, client_name, client_phone, client_email, " +
                "sale_date, sale_time, subtotal, discount_amount, discount_percent, tip_amount, tip_percent, " +
                "total, payment_method, payment_amount, change_amount, split_cash_amount, split_card_amount, " +
                "status, notes, bill_number, bill_id, appointment_id, tax_amount, tax_rate, drawer_session_id, " +
                "created_at, updated_at) " +
                "VALUES (?,?,?,?,?,?,?::date,?::time,?,?,?,?,?,?,?,?,?,?,?,'COMPLETED',?,?,?,?,?,?,?,?,?) RETURNING id"),
                eq(Long.class), args.capture());
        // appointment_id is followed by tax_amount, tax_rate, drawer_session_id, created_at, updated_at.
        assertThat(args.getValue()[args.getValue().length - 6]).isEqualTo(99L);
    }

    @Test
    void appointmentLinkageFailureFallsBackWithoutBlockingTheSale() {
        // Never let the appointments-linkage nicety block a real checkout — e.g. the
        // no_overlap_booking exclusion rejecting the same staff at the same second,
        // or (the real CI failure this guards against) a stale business_id tripping
        // a foreign-key violation. Whatever the linker throws must be swallowed here
        // — see WalkInAppointmentLinker's javadoc for why it must NOT be swallowed
        // inside the linker itself.
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(appointmentLinker.tryCreateLinkedAppointment(eq(1), any(), any(), any(), any(), any()))
                .thenThrow(new RuntimeException("exclusion violation"));
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(43L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(43L)))
                .thenReturn(List.of(Map.of("id", 43L, "total", new BigDecimal("30.00"))));

        SaleRequest r = sale(new BigDecimal("30.00"), null, "CASH", null, null,
                List.of(item("Cut", "30.00", 1)));

        Map<String, Object> out = svc.create(r, "key-3");

        assertThat(out).containsEntry("id", 43L);
        ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
        verify(jdbc).queryForObject(contains("INSERT INTO sales"), eq(Long.class), args.capture());
        assertThat(args.getValue()[args.getValue().length - 3]).isNull();
    }

    @Test
    void walkInFlagsAStaffConflictButStillCompletesTheSale() {
        // #286: a walk-in for a staff member already in a confirmed appointment right
        // now must still succeed (never block real revenue) but flag the conflict.
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(jdbc.queryForList(contains("FROM appointments WHERE staff_id = ? AND business_id = ?"),
                eq(Integer.class), any(Object[].class))).thenReturn(List.of(77));
        when(appointmentLinker.tryCreateLinkedAppointment(eq(1), any(), any(), any(), any(), any()))
                .thenReturn(null);
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(42L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(42L)))
                .thenReturn(List.of(Map.of("id", 42L, "total", new BigDecimal("30.00"))));

        SaleRequest r = new SaleRequest(1, 5, null, null, "C", null, null, null, null,
                new BigDecimal("30.00"), null, null, null, null, null, null, null, null, "CASH", null,
                null, null, List.of(item("Cut", "30.00", 1)));

        java.util.UUID ref77 = java.util.UUID.fromString("6f1c2a3b-0000-4000-8000-000000000077");
        when(jdbc.queryForList(org.mockito.ArgumentMatchers.contains("SELECT public_id FROM appointments"),
                        org.mockito.ArgumentMatchers.eq(java.util.UUID.class), org.mockito.ArgumentMatchers.any()))
                .thenReturn(List.of(ref77));
        Map<String, Object> out = svc.create(r, "key-conflict");

        // The conflicting booking goes out as its public UUID, never the numeric id (V119).
        assertThat(out).containsEntry("staffConflict", true).containsEntry("conflictingAppointmentId", ref77);
    }

    @Test
    void walkInWithNoConflictReportsNone() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(jdbc.queryForList(contains("FROM appointments WHERE staff_id = ? AND business_id = ?"),
                eq(Integer.class), any(Object[].class))).thenReturn(List.of());
        when(appointmentLinker.tryCreateLinkedAppointment(eq(1), any(), any(), any(), any(), any()))
                .thenReturn(null);
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(43L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(43L)))
                .thenReturn(List.of(Map.of("id", 43L, "total", new BigDecimal("30.00"))));

        SaleRequest r = new SaleRequest(1, 5, null, null, "C", null, null, null, null,
                new BigDecimal("30.00"), null, null, null, null, null, null, null, null, "CASH", null,
                null, null, List.of(item("Cut", "30.00", 1)));

        Map<String, Object> out = svc.create(r, "key-noconflict");

        assertThat(out).containsEntry("staffConflict", false);
        assertThat(out.get("conflictingAppointmentId")).isNull();
    }

    @Test
    void sellingAProductLineItemDecrementsStock() {
        // #290: a PRODUCT-type line item's serviceId is the product id being sold.
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(50L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(50L)))
                .thenReturn(List.of(Map.of("id", 50L, "total", new BigDecimal("15.00"))));
        SaleItemRequest productItem = new SaleItemRequest(9, "Shampoo", "PRODUCT", 2, new BigDecimal("7.50"), null, null);

        svc.create(sale(new BigDecimal("15.00"), null, "CASH", null, null, List.of(productItem)), "key-product");

        verify(productApi).decrementStock(9L, 2);
    }

    @Test
    void sellingAServiceLineItemNeverTouchesStock() {
        when(idem.lookup(eq("sale"), any())).thenReturn(Optional.empty());
        when(jdbc.queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class)))
                .thenReturn(51L);
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(51L)))
                .thenReturn(List.of(Map.of("id", 51L, "total", new BigDecimal("30.00"))));

        svc.create(sale(new BigDecimal("30.00"), null, "CASH", null, null, List.of(item("Cut", "30.00", 1))), "key-service");

        verify(productApi, never()).decrementStock(org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void idempotentReplayReturnsExistingSaleWithoutInserting() {
        when(idem.lookup("sale", "dup")).thenReturn(Optional.of(7L));
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), eq(7L)))
                .thenReturn(List.of(Map.of("id", 7L)));

        Map<String, Object> out = svc.create(sale(null, null, "CASH", null, null, List.of()), "dup");

        assertThat(out).containsEntry("id", 7L);
        verify(jdbc, never()).queryForObject(contains("INSERT INTO sales"), eq(Long.class), any(Object[].class));
    }

    @Test
    void getByIdFallsBackToAppointmentThen404() {
        when(jdbc.queryForList(contains("FROM sales s LEFT JOIN sale_items"), anyLong())).thenReturn(List.of());
        when(jdbc.queryForList(contains("FROM appointments WHERE id = ?"), anyLong())).thenReturn(List.of());
        assertThatThrownBy(() -> svc.getById(999L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }

    @Test
    void voidingAVisitTicketRevertsEveryLinkedAppointment() {
        when(jdbc.query(contains("SELECT appointment_id FROM sales"), any(org.springframework.jdbc.core.ResultSetExtractor.class),
                eq(7L))).thenReturn(11L);
        when(jdbc.queryForList(contains("FROM sale_appointments"), eq(Long.class), eq(7L)))
                .thenReturn(List.of(11L, 12L));
        when(jdbc.update(contains("UPDATE sales SET status = 'CANCELLED'"), any(), eq(7L))).thenReturn(1);

        svc.cancel(7L);

        verify(refunds).reconcileCancelledSale(eq(11L), eq(7L), any());
        verify(refunds).reconcileCancelledSale(eq(12L), eq(7L), any());
        verify(refunds, org.mockito.Mockito.times(2)).reconcileCancelledSale(anyLong(), eq(7L), any());
    }

    @Test
    void cancelHitsSalesFirstThenAppointmentThen404() {
        // sale row cancelled
        when(jdbc.update(contains("UPDATE sales SET status = 'CANCELLED'"), any(), eq(1L))).thenReturn(1);
        svc.cancel(1L);
        verify(jdbc, never()).update(contains("UPDATE appointments SET status = 'CANCELLED'"), any(), eq(1L));

        // no sale, no appointment → 404
        when(jdbc.update(contains("UPDATE sales SET status = 'CANCELLED'"), any(), eq(2L))).thenReturn(0);
        when(jdbc.update(contains("UPDATE appointments SET status = 'CANCELLED'"), any(), eq(2L))).thenReturn(0);
        assertThatThrownBy(() -> svc.cancel(2L))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("404");
    }
}
