package com.booksy.payment.money;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import com.booksy.platform.ids.api.IdOf;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * The salon's money, past the point where Stripe stops caring: payouts, tips, the cash
 * drawer, invoices and kept deposits.
 *
 * <p>Everything hangs off {@code /api/businesses/{businessId}/…} on purpose — that prefix
 * is already mapped to {@code @self} in the tenant filter, so one salon cannot read
 * another's takings without a second authorization mechanism being invented for it.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}")
public class MoneyController {

    private final PayoutService payouts;
    private final TipService tips;
    private final CashDrawerService drawer;
    private final IssuedInvoiceService invoices;
    private final DepositForfeitService forfeits;
    private final MoneySettingsService settings;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    public MoneyController(PayoutService payouts, TipService tips, CashDrawerService drawer,
                           IssuedInvoiceService invoices, DepositForfeitService forfeits,
                           MoneySettingsService settings, com.booksy.booking.api.BookingRefs bookingRefs) {
        this.settings = settings;
        this.bookingRefs = bookingRefs;
        this.payouts = payouts;
        this.tips = tips;
        this.drawer = drawer;
        this.invoices = invoices;
        this.forfeits = forfeits;
    }

    // ----- the settings behind all of it -----

    @GetMapping("/money-settings")
    public Map<String, Object> moneySettings(@PathVariable long businessId) {
        return settings.get(businessId);
    }

    @PutMapping("/money-settings")
    public Map<String, Object> updateMoneySettings(@PathVariable long businessId,
                                                   @RequestBody MoneySettingsService.MoneySettings body) {
        return settings.update(businessId, body);
    }

    // ----- payouts -----

    @com.booksy.payment.PaymentIdsOut.Out(nested = {"batches=PAYOUT_BATCH"})
    @GetMapping("/payouts")
    public Map<String, Object> payouts(@PathVariable long businessId) {
        return payouts.overview(businessId);
    }

    @com.booksy.payment.PaymentIdsOut.Out(value = PublicIdKind.PAYOUT_BATCH, nested = {"items=PAYOUT_ITEM"})
    @GetMapping("/payouts/{batchId}")
    public Map<String, Object> payout(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYOUT_BATCH) long batchId) {
        return payouts.batch(businessId, batchId);
    }

    @com.booksy.payment.PaymentIdsOut.Out(value = PublicIdKind.PAYOUT_BATCH, nested = {"items=PAYOUT_ITEM"})
    @PostMapping("/payouts/close")
    public Map<String, Object> closePayout(
            @PathVariable long businessId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodStart,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate periodEnd) {
        return payouts.closePeriod(businessId, periodStart, periodEnd);
    }

    @com.booksy.payment.PaymentIdsOut.Out(value = PublicIdKind.PAYOUT_BATCH, nested = {"items=PAYOUT_ITEM"})
    @PutMapping("/payouts/{batchId}/status")
    public Map<String, Object> payoutStatus(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.PAYOUT_BATCH) long batchId,
                                            @RequestBody PayoutStatusRequest body) {
        return payouts.markStatus(businessId, batchId, body.status(), body.reference());
    }

    public record PayoutStatusRequest(String status, String reference) {}

    // ----- tips -----

    @GetMapping("/tips")
    public Map<String, Object> tipSummary(@PathVariable long businessId,
                                          @RequestParam(required = false) String from,
                                          @RequestParam(required = false) String to) {
        return tips.summary(businessId, from, to);
    }

    @GetMapping("/tips/lines")
    public List<Map<String, Object>> tipLines(@PathVariable long businessId,
                                              @RequestParam(required = false) @IdOf(PublicIdKind.STAFF) Long staffId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to) {
        return tips.list(businessId, staffId, from, to);
    }

    @PostMapping("/tips")
    public Map<String, Object> recordTip(@PathVariable long businessId, @RequestBody TipRequest body) {
        return tips.record(businessId, body.saleId(), bookingRefs.resolveOrNull(body.bookingId()), body.staffId(),
                body.amount(), body.method());
    }

    public record TipRequest(@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SALE) Long saleId, String bookingId, Long staffId, BigDecimal amount, String method) {}

    @PostMapping("/tips/payout")
    public Map<String, Object> payTips(@PathVariable long businessId, @RequestBody TipPayoutRequest body) {
        return tips.payOut(businessId, body.staffId(), body.upTo());
    }

    public record TipPayoutRequest(@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId, String upTo) {}

    // ----- cash drawer -----

    @com.booksy.payment.PaymentIdsOut.Out(value = PublicIdKind.CASH_DRAWER_SESSION, nested = {"movements=CASH_DRAWER_MOVEMENT"})
    @GetMapping("/cash-drawer")
    public Map<String, Object> currentDrawer(@PathVariable long businessId) {
        return drawer.current(businessId);
    }

    @com.booksy.payment.PaymentIdsOut.Out(PublicIdKind.CASH_DRAWER_SESSION)
    @GetMapping("/cash-drawer/history")
    public List<Map<String, Object>> drawerHistory(@PathVariable long businessId,
                                                   @RequestParam(defaultValue = "30") int limit) {
        return drawer.history(businessId, limit);
    }

    @com.booksy.payment.PaymentIdsOut.Out(value = PublicIdKind.CASH_DRAWER_SESSION, nested = {"movements=CASH_DRAWER_MOVEMENT"})
    @PostMapping("/cash-drawer/open")
    public Map<String, Object> openDrawer(@PathVariable long businessId, @RequestBody DrawerOpenRequest body) {
        return drawer.open(businessId, body.openingFloat(), body.staffId());
    }

    public record DrawerOpenRequest(BigDecimal openingFloat, @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId) {}

    @com.booksy.payment.PaymentIdsOut.Out(value = PublicIdKind.CASH_DRAWER_SESSION, nested = {"movements=CASH_DRAWER_MOVEMENT"})
    @PostMapping("/cash-drawer/{sessionId}/close")
    public Map<String, Object> closeDrawer(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CASH_DRAWER_SESSION) long sessionId,
                                           @RequestBody DrawerCloseRequest body) {
        return drawer.close(businessId, sessionId, body.countedCash(), body.staffId(), body.notes());
    }

    public record DrawerCloseRequest(BigDecimal countedCash, @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId, String notes) {}

    @PostMapping("/cash-drawer/{sessionId}/movements")
    public Map<String, Object> drawerMovement(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.CASH_DRAWER_SESSION) long sessionId,
                                              @RequestBody DrawerMovementRequest body) {
        return drawer.move(businessId, sessionId, body.direction(), body.amount(), body.reason(), body.staffId());
    }

    public record DrawerMovementRequest(String direction, BigDecimal amount, String reason, @com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.STAFF) Long staffId) {}

    // ----- invoices -----

    @com.booksy.payment.PaymentIdsOut.Out(PublicIdKind.INVOICE)
    @GetMapping("/invoices")
    public List<Map<String, Object>> invoices(@PathVariable long businessId,
                                              @RequestParam(required = false) String from,
                                              @RequestParam(required = false) String to) {
        return invoices.list(businessId, from, to);
    }

    @com.booksy.payment.PaymentIdsOut.Out(PublicIdKind.INVOICE)
    @GetMapping("/invoices/{invoiceId}")
    public Map<String, Object> invoice(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.INVOICE) long invoiceId) {
        return invoices.get(businessId, invoiceId);
    }

    @com.booksy.payment.PaymentIdsOut.Out(PublicIdKind.INVOICE)
    @PostMapping("/invoices")
    public Map<String, Object> issueInvoice(@PathVariable long businessId, @RequestBody InvoiceRequest body) {
        return invoices.issueForSale(businessId, body.saleId(),
                new IssuedInvoiceService.BuyerDetails(body.buyerName(), body.buyerAddress(),
                        body.buyerTaxNumber(), body.buyerEmail()));
    }

    public record InvoiceRequest(@com.fasterxml.jackson.databind.annotation.JsonDeserialize(using = com.booksy.payment.IdOfJson.class) @com.booksy.platform.ids.api.IdOf(com.booksy.platform.ids.api.PublicIdKind.SALE) long saleId, String buyerName, String buyerAddress,
                                 String buyerTaxNumber, String buyerEmail) {}

    @com.booksy.payment.PaymentIdsOut.Out(PublicIdKind.INVOICE)
    @PostMapping("/invoices/{invoiceId}/void")
    public Map<String, Object> voidInvoice(@PathVariable long businessId, @PathVariable @IdOf(PublicIdKind.INVOICE) long invoiceId,
                                           @RequestBody(required = false) VoidRequest body) {
        return invoices.voidInvoice(businessId, invoiceId, body != null ? body.reason() : null);
    }

    public record VoidRequest(String reason) {}

    // ----- kept deposits -----

    @GetMapping("/deposit-forfeits")
    public Map<String, Object> forfeitReport(@PathVariable long businessId,
                                             @RequestParam(required = false) String from,
                                             @RequestParam(required = false) String to) {
        return forfeits.report(businessId, from, to);
    }

    @GetMapping("/deposit-forfeits/eligible")
    public List<Map<String, Object>> forfeitEligible(@PathVariable long businessId) {
        return forfeits.eligible(businessId);
    }

    @PostMapping("/deposit-forfeits/{bookingId}")
    public Map<String, Object> keepDeposit(@PathVariable long businessId, @PathVariable("bookingId") String bookingRef,
                                            @RequestBody(required = false) VoidRequest body) {
        return forfeits.forfeit(businessId, bookingRefs.resolve(bookingRef), body != null ? body.reason() : null);
    }

    @DeleteMapping("/deposit-forfeits/{bookingId}")
    public Map<String, Object> releaseDeposit(@PathVariable long businessId, @PathVariable("bookingId") String bookingRef) {
        return forfeits.release(businessId, bookingRefs.resolve(bookingRef));
    }
}
