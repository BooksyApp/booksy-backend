package com.booksy.booking.controller;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import jakarta.validation.Valid;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import com.booksy.booking.dto.SaleRequest;
import com.booksy.booking.service.InvoiceService;
import com.booksy.booking.service.SaleRefundService;
import com.booksy.booking.service.SalesLedgerService;
import com.booksy.booking.service.SalesService;
import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.web.PageBounds;

/**
 * Sales endpoints — a "sale" is a completed appointment or a manual walk-in
 * transaction, stored in the {@code sales} / {@code sale_items} tables.
 *
 * GET    /api/sales/business/{businessId}   list sales (by date or range)
 * GET    /api/sales/{id}                    get a single sale
 * POST   /api/sales                         create a manual sale
 * DELETE /api/sales/{id}                    cancel a sale
 *
 * #72: all SQL / assembly lives in {@link SalesService}; the body is a typed
 * {@link SaleRequest} instead of a raw map.
 */
@com.booksy.platform.ids.api.IdsOut(value = com.booksy.platform.ids.api.PublicIdKind.SALE, nested = {@com.booksy.platform.ids.api.IdsOut.Nest(key = "items", kind = com.booksy.platform.ids.api.PublicIdKind.SALE_ITEM), @com.booksy.platform.ids.api.IdsOut.Nest(key = "business", kind = com.booksy.platform.ids.api.PublicIdKind.BUSINESS)})
@RestController
@RequestMapping("/api/sales")
public class SalesController {

    private final SalesService sales;
    private final InvoiceService invoices;
    private final SaleRefundService saleRefunds;
    private final SalesLedgerService ledger;

    public SalesController(SalesService sales, InvoiceService invoices, SaleRefundService saleRefunds,
            SalesLedgerService ledger) {
        this.sales = sales;
        this.invoices = invoices;
        this.saleRefunds = saleRefunds;
        this.ledger = ledger;
    }

    /**
     * HUB-V3: the payments ledger — every payment in a period (till sales with their tenders,
     * refunds and what is owed, online gift cards and wallet top-ups), with daily and per-method
     * totals. Filters: method (CASH, CARD_TERMINAL, GIFT_CARD, WALLET, ONLINE, DEBT…), staffId,
     * status (PAID, PARTIAL, OWED, REFUNDED, PART_REFUNDED, VOID) and q (client or bill number).
     */
    @GetMapping("/business/{businessId}/ledger")
    @com.booksy.platform.ids.api.IdsOut(
            value = PublicIdKind.BUSINESS,
            nested = @com.booksy.platform.ids.api.IdsOut.Nest(key = "rows", kind = PublicIdKind.SALE))
    public Map<String, Object> ledger(
            @PathVariable long businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String method,
            @RequestParam(required = false) @IdOf(PublicIdKind.STAFF) Long staffId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String q) {
        return ledger.ledger(businessId, from, to, method, staffId, status, q);
    }

    @GetMapping("/business/{businessId}")
    public List<Map<String, Object>> getSalesByBusiness(
            @PathVariable int businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        return sales.listByBusiness(businessId, date, startDate, endDate, PageBounds.of(limit, offset));   // #157
    }

    @GetMapping("/business/{businessId}/staff/{staffId}")
    public List<Map<String, Object>> getSalesByBusinessAndStaff(
            @PathVariable int businessId,
            @PathVariable @IdOf(PublicIdKind.STAFF) long staffId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(required = false) Integer limit,
            @RequestParam(required = false) Integer offset) {
        // #289: batch-payout pipeline needs sales scoped to one staff member within a business.
        return sales.listByBusiness(businessId, date, startDate, endDate, PageBounds.of(limit, offset))
                .stream()
                .filter(s -> {
                    Object sid = s.get("staffId");
                    return sid != null && ((Number) sid).longValue() == staffId;
                })
                .toList();
    }

    @GetMapping("/{id}")
    public Map<String, Object> getSaleById(@PathVariable @IdOf(PublicIdKind.SALE) long id) {
        return sales.getById(id);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> createSale(@Valid @RequestBody SaleRequest body,
                                          @RequestHeader(value = "Idempotency-Key", required = false) String idemKey) {
        return sales.create(body, idemKey);
    }

    /** FG-W6-08: what is left to refund on a sale, its refunds, and whether it was paid online. */
    @GetMapping("/{id}/refunds")
    public Map<String, Object> refundSummary(@PathVariable @IdOf(PublicIdKind.SALE) long id) {
        return saleRefunds.summary(id);
    }

    /**
     * FG-W6-08: refund a completed sale, fully or partly. Body: {@code lines} (sale item id +
     * quantity) or {@code amount}; {@code method} (CASH, CARD_TERMINAL, CHECK); {@code reason}
     * (required). The caller is the verified {@code X-User-Id}; the owner or a manager of the sale's
     * salon may refund. Any staff id in the body is ignored.
     */
    @PostMapping("/{id}/refunds")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> refund(@PathVariable @IdOf(PublicIdKind.SALE) long id,
                                      @RequestHeader(value = "X-User-Id", required = false) String userIdHeader,
                                      @RequestBody SaleRefundService.RefundRequest body) {
        return saleRefunds.refund(id, parseUserId(userIdHeader), body);
    }

    private static Long parseUserId(String header) {
        if (header == null || header.isBlank()) return null;
        try {
            return Long.parseLong(header.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelSale(@PathVariable @IdOf(PublicIdKind.SALE) long id) {
        sales.cancel(id);
    }

    /** #294: structured invoice for a single sale. */
    @GetMapping("/{id}/invoice")
    public Map<String, Object> invoice(@PathVariable @IdOf(PublicIdKind.SALE) long id) {
        return invoices.forSale(id);
    }

    /** #294: every invoice for a business, newest first, optionally bounded by sale date. */
    @GetMapping("/business/{businessId}/invoices")
    public List<Map<String, Object>> invoices(
            @PathVariable long businessId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return invoices.forBusiness(businessId, from, to);
    }
}
