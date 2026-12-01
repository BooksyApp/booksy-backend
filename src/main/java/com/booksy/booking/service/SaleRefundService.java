package com.booksy.booking.service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.catalog.api.ProductApi;
import com.booksy.growth.api.StoredValueApi;
import com.booksy.payment.api.CommissionApi;
import com.booksy.platform.audit.AuditLogService;
import com.booksy.platform.ids.api.IdRefs;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * FG-W6-08: refund a completed till sale, fully or in part, at the till.
 *
 * <p>Chosen by lines (quantities of sale items, priced at list price and prorated for the sale's
 * discount, tip excluded) or by a typed amount. Stored as a {@code sale_refunds} row plus a
 * negative {@code sale_payments} row, so the day's takings net out by method. Product lines put
 * their stock back. A cash refund is paid out of the open cash drawer, the way a cash sale is
 * paid into it. A gift card refund puts the value back on the card. The commission for the
 * refunded service lines is reversed. Owner or manager only; a reason is required. Sales paid
 * online are refunded through the Stripe Refund API (method ONLINE).
 */
@Service
public class SaleRefundService {

    private static final Set<String> METHODS = Set.of("CASH", "CARD_TERMINAL", "CHECK", "GIFT_CARD");
    private static final BigDecimal CENT = new BigDecimal("0.01");

    private final JdbcTemplate jdbc;
    private final ProductApi productApi;
    private final AuditLogService audit;
    private final StoredValueApi storedValue;
    private final CommissionApi commissions;
    private final PublicIds publicIds;
    private final PaymentService payments;

    public SaleRefundService(JdbcTemplate jdbc, ProductApi productApi, AuditLogService audit,
                             StoredValueApi storedValue, CommissionApi commissions, PublicIds publicIds,
                             PaymentService payments) {
        this.payments = payments;
        this.publicIds = publicIds;
        this.jdbc = jdbc;
        this.productApi = productApi;
        this.storedValue = storedValue;
        this.commissions = commissions;
        this.audit = audit;
    }

    private com.booksy.payment.api.WalletApi walletApi;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setWalletApi(com.booksy.payment.api.WalletApi walletApi) {
        this.walletApi = walletApi;
    }

    /** What is left to refund on a sale, and whether it was paid online. */
    public Map<String, Object> summary(long saleId) {
        Map<String, Object> sale = loadSale(saleId);
        BigDecimal total = money(sale.get("total"));
        BigDecimal refunded = refundedSoFar(saleId);
        boolean online = isOnline(sale.get("appointment_id"));
        List<Map<String, Object>> refunds = jdbc.queryForList(
                "SELECT amount, method, reason, created_at FROM sale_refunds WHERE sale_id = ? ORDER BY created_at DESC, id DESC",
                saleId);
        return Map.of("status", String.valueOf(sale.get("status")), "total", total, "refunded", refunded,
                "refundable", total.subtract(refunded).max(BigDecimal.ZERO), "onlinePayment", online,
                "refunds", refunds);
    }

    /**
     * @param callerUserId the verified caller (X-User-Id set by the edge filter), never a body field
     */
    @Transactional
    public Map<String, Object> refund(long saleId, Long callerUserId, RefundRequest req) {
        if (req == null) throw bad("Request body is required");
        String reason = req.reason() == null ? "" : req.reason().trim();
        if (reason.isEmpty()) throw bad("A reason is required");
        if (reason.length() > 255) throw bad("Reason must be at most 255 characters");
        String method = req.method() == null || req.method().isBlank() ? "CASH" : req.method().trim().toUpperCase();
        if (!METHODS.contains(method)) throw bad("Refund method must be CASH, CARD_TERMINAL, CHECK or GIFT_CARD");

        // Lock the sale row so two refunds cannot both see the same amount left to refund.
        Map<String, Object> sale = jdbc.queryForList(
                "SELECT id, business_id, status, total, subtotal, tip_amount, appointment_id FROM sales WHERE id = ? FOR UPDATE",
                saleId).stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found"));
        long businessId = ((Number) sale.get("business_id")).longValue();
        Long actorStaffId = requireOwnerOrManager(businessId, callerUserId);

        if (!"COMPLETED".equals(String.valueOf(sale.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Only a completed sale can be refunded");
        }
        // FG-W6-08: a sale paid online goes back to the customer's card through the Stripe
        // Refund API, whatever method the caller picked.
        String intent = onlineIntent(sale.get("appointment_id"));
        if (intent != null) method = "ONLINE";

        BigDecimal total = money(sale.get("total"));
        BigDecimal refunded = refundedSoFar(saleId);
        BigDecimal refundable = total.subtract(refunded);
        if (refundable.compareTo(CENT) < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "This sale is already fully refunded");
        }

        List<LineRefund> lines = new ArrayList<>();
        BigDecimal amount;
        if (req.lines() != null && !req.lines().isEmpty()) {
            // Line prices are list prices; prorate them for the sale's discount. Tip is never refunded here.
            BigDecimal subtotal = money(sale.get("subtotal"));
            BigDecimal tip = money(sale.get("tip_amount"));
            BigDecimal net = subtotal.signum() > 0
                    ? total.subtract(tip).divide(subtotal, 10, RoundingMode.HALF_UP) : BigDecimal.ONE;
            amount = BigDecimal.ZERO;
            for (LineRequest l : req.lines()) {
                if (l == null || l.saleItemId() == null || l.quantity() == null || l.quantity() <= 0) {
                    throw bad("Each refund line needs a sale item and a quantity above 0");
                }
                long itemId = saleItemId(l.saleItemId());
                Map<String, Object> item = jdbc.queryForList(
                        "SELECT id, service_type, service_id, quantity, unit_price FROM sale_items WHERE id = ? AND sale_id = ?",
                        itemId, saleId).stream().findFirst()
                        .orElseThrow(() -> bad("A refund line is not on this sale"));
                int itemQty = item.get("quantity") == null ? 1 : ((Number) item.get("quantity")).intValue();
                long alreadyQty = ((Number) jdbc.queryForObject(
                        "SELECT COALESCE(SUM(quantity), 0) FROM sale_refund_lines WHERE sale_item_id = ?",
                        Long.class, itemId)).longValue();
                if (l.quantity() + alreadyQty > itemQty) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT,
                            "Only " + (itemQty - alreadyQty) + " left to refund on this line");
                }
                BigDecimal lineAmount = money(item.get("unit_price")).multiply(BigDecimal.valueOf(l.quantity()))
                        .multiply(net).setScale(2, RoundingMode.HALF_UP);
                amount = amount.add(lineAmount);
                lines.add(new LineRefund(itemId, l.quantity(), lineAmount,
                        String.valueOf(item.get("service_type")),
                        item.get("service_id") == null ? null : ((Number) item.get("service_id")).longValue()));
            }
            amount = amount.setScale(2, RoundingMode.HALF_UP);
        } else {
            amount = money(req.amount());
        }

        if (amount.compareTo(CENT) < 0) throw bad("Pick lines or enter an amount above 0");
        if (amount.compareTo(refundable) > 0) {
            throw bad("Refund " + amount + " is more than the " + refundable + " left to refund");
        }

        // booqi wallet: whatever part of this sale was paid from a wallet goes back to that wallet
        // (and the salon's payable is offset), whatever method the caller picked. The rest, if the
        // bill was mixed, goes back by the chosen method.
        BigDecimal walletPart = BigDecimal.ZERO;
        if (walletApi != null && intent == null) {
            BigDecimal can = walletApi.refundableOnSale(saleId);
            if (can.signum() > 0) {
                walletPart = walletApi.refundSale(saleId, amount.min(can),
                        saleId + ":" + refunded.toPlainString() + ":" + amount.toPlainString());
            }
        }
        BigDecimal otherPart = amount.subtract(walletPart);
        if (walletPart.signum() > 0 && otherPart.signum() == 0) method = "BOOQI_WALLET";

        // Money first: if Stripe refuses, nothing below is recorded (the 502 rolls the transaction back).
        // The idempotency key makes a retried request after a timeout reuse the same Stripe refund.
        String stripeRefundId = intent == null ? null
                : payments.refund(intent, amount, reason, "sale-refund-" + saleId + "-" + refunded.toPlainString()
                        + "-" + amount.toPlainString());

        // A gift card refund needs a card of this salon: the code given, or the one the sale was paid with.
        String giftCardCode = "GIFT_CARD".equals(method) ? resolveGiftCard(saleId, req.giftCardCode()) : null;

        Long refundId = jdbc.queryForObject(
                "INSERT INTO sale_refunds (business_id, sale_id, amount, method, reason, staff_id, stripe_refund_id) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class, businessId, saleId, amount, method, reason, actorStaffId, stripeRefundId);
        for (LineRefund l : lines) {
            jdbc.update("INSERT INTO sale_refund_lines (refund_id, sale_item_id, quantity, amount) VALUES (?, ?, ?, ?)",
                    refundId, l.saleItemId(), l.quantity(), l.amount());
            if ("PRODUCT".equalsIgnoreCase(l.serviceType()) && l.productId() != null) {
                productApi.restoreStock(businessId, l.productId(), l.quantity());
            }
        }
        if (walletPart.signum() > 0) {
            jdbc.update("INSERT INTO sale_payments (sale_id, method, amount, reference) VALUES (?, 'BOOQI_WALLET', ?, ?)",
                    saleId, walletPart.negate(), "REFUND:" + refundId);
        }
        if (otherPart.signum() > 0) {
            jdbc.update("INSERT INTO sale_payments (sale_id, method, amount, reference) VALUES (?, ?, ?, ?)",
                    saleId, method, otherPart.negate(), "REFUND:" + refundId);
        }

        if ("CASH".equals(method)) {
            // Cash handed back comes out of the open drawer, as a cash sale put it in.
            writeCashOut(businessId, refundId, otherPart, actorStaffId);
        }
        if (giftCardCode != null) {
            storedValue.refundGiftCard(businessId, giftCardCode, otherPart);
        }
        reverseCommissions(businessId, saleId, lines);

        BigDecimal refundedNow = refunded.add(amount);
        if (refundedNow.compareTo(total) >= 0) {
            jdbc.update("UPDATE sales SET status = 'REFUNDED' WHERE id = ?", saleId);
        }
        audit.record(businessId, null, "POST", "sale", String.valueOf(saleId), "/api/sales/" + saleId + "/refunds",
                200, "Refund " + amount + " " + method + " by user " + callerUserId + ": " + reason);

        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("amount", amount);
        out.put("method", method);
        out.put("saleStatus", refundedNow.compareTo(total) >= 0 ? "REFUNDED" : "COMPLETED");
        out.put("refunded", refundedNow);
        out.put("refundable", total.subtract(refundedNow).max(BigDecimal.ZERO));
        return out;
    }

    /**
     * Owner or manager of this salon, judged from the verified caller id only. The caller's active
     * staff row in this salon must carry the owner role or a role with REFUNDS; the salon's owner account
     * passes without a staff row. Returns the caller's staff id (null for an owner without one).
     * Another salon's staff never match, because the lookup is bound to {@code businessId}.
     */
    private Long requireOwnerOrManager(long businessId, Long callerUserId) {
        if (callerUserId == null) throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the owner or a manager can refund");
        List<Map<String, Object>> owners = jdbc.queryForList(
                "SELECT owner_id FROM businesses WHERE id = ?", businessId);
        boolean salonOwner = !owners.isEmpty() && owners.get(0).get("owner_id") != null
                && ((Number) owners.get(0).get("owner_id")).longValue() == callerUserId;
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT s.id, s.role, r.is_owner, r.name, (('sale.refund' = ANY (COALESCE(r.permissions, '{}'))) OR ('REFUNDS' = ANY (COALESCE(r.permissions, '{}')))) AS can_refund FROM staff s "
                + "LEFT JOIN business_roles r ON r.id = s.role_id "
                + "WHERE s.business_id = ? AND s.user_id = ? AND s.is_active = TRUE", businessId, callerUserId);
        if (!rows.isEmpty()) {
            Map<String, Object> r = rows.get(0);
            boolean owner = "OWNER".equalsIgnoreCase(String.valueOf(r.get("role"))) || Boolean.TRUE.equals(r.get("is_owner"));
            // ROLES-2026-12: the role's refund permission (sale.refund, or REFUNDS before V422) decides, not its name.
            boolean manager = Boolean.TRUE.equals(r.get("can_refund"));
            if (owner || manager) return ((Number) r.get("id")).longValue();
        }
        if (salonOwner) return null;
        throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Only the owner or a manager can refund");
    }

    private Map<String, Object> loadSale(long saleId) {
        return jdbc.queryForList("SELECT id, business_id, status, total, appointment_id FROM sales WHERE id = ?", saleId)
                .stream().findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Sale not found"));
    }

    private BigDecimal refundedSoFar(long saleId) {
        BigDecimal v = jdbc.queryForObject(
                "SELECT COALESCE(SUM(-amount), 0) FROM sale_payments WHERE sale_id = ? AND amount < 0",
                BigDecimal.class, saleId);
        return v == null ? BigDecimal.ZERO : v.setScale(2, RoundingMode.HALF_UP);
    }

    private boolean isOnline(Object appointmentId) {
        return onlineIntent(appointmentId) != null;
    }

    /** The Stripe PaymentIntent the sale's booking was paid with, or null when it was not paid online. */
    private String onlineIntent(Object appointmentId) {
        if (appointmentId == null) return null;
        List<String> r = jdbc.queryForList(
                "SELECT stripe_payment_intent FROM appointments WHERE id = ? AND stripe_payment_intent IS NOT NULL "
                + "AND stripe_payment_intent <> ''",
                String.class, ((Number) appointmentId).longValue());
        return r.isEmpty() ? null : r.get(0);
    }

    private static BigDecimal money(Object v) {
        if (v == null) return BigDecimal.ZERO;
        if (v instanceof BigDecimal b) return b.setScale(2, RoundingMode.HALF_UP);
        return new BigDecimal(String.valueOf(v)).setScale(2, RoundingMode.HALF_UP);
    }

    private static ResponseStatusException bad(String msg) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, msg);
    }

    /** The gift card code to refund to, or null to use the card the sale was paid with. */
    private String resolveGiftCard(long saleId, String requested) {
        if (requested != null && !requested.isBlank()) return requested.trim();
        List<String> codes = jdbc.queryForList(
                "SELECT DISTINCT reference FROM sale_payments WHERE sale_id = ? AND method = 'GIFT_CARD' "
                + "AND amount > 0 AND reference IS NOT NULL", String.class, saleId);
        if (codes.size() == 1) return codes.get(0);
        throw bad("Give the gift card code to refund to");
    }

    /** Cash handed back: an OUT movement on the open drawer, or none when no drawer is open. */
    /** A sale item from a refund line: the public id the hub holds, or a plain number. */
    private long saleItemId(Object raw) {
        try {
            Long id = IdRefs.toId(publicIds, PublicIdKind.SALE_ITEM, raw);
            if (id == null) throw bad("Each refund line needs a sale item and a quantity above 0");
            return id;
        } catch (IllegalArgumentException e) {
            throw bad("A refund line is not on this sale");
        }
    }

    private void writeCashOut(long businessId, long refundId, BigDecimal amount, Long staffId) {
        Long session = jdbc.query(
                "SELECT id FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN' "
                + "ORDER BY opened_at DESC LIMIT 1",
                rs -> rs.next() ? rs.getLong(1) : null, businessId);
        if (session == null) return;
        jdbc.update("INSERT INTO cash_drawer_movements (session_id, business_id, direction, amount, reason, created_by) "
                + "VALUES (?, ?, 'OUT', ?, ?, ?)", session, businessId, amount, "Refund #" + refundId, staffId);
    }

    /**
     * Takes back the share of each refunded service's commission: the refunded quantity over the
     * quantity sold on the sale. Products carry no commission, so they are skipped.
     */
    private void reverseCommissions(long businessId, long saleId, List<LineRefund> lines) {
        Map<Long, Integer> refundedQty = new java.util.LinkedHashMap<>();
        for (LineRefund l : lines) {
            if (l.productId() == null || "PRODUCT".equalsIgnoreCase(l.serviceType())) continue;
            refundedQty.merge(l.productId(), l.quantity(), Integer::sum);
        }
        if (refundedQty.isEmpty()) return;
        List<CommissionApi.Reversal> reversals = new ArrayList<>();
        for (Map.Entry<Long, Integer> e : refundedQty.entrySet()) {
            Long soldQty = jdbc.queryForObject(
                    "SELECT COALESCE(SUM(quantity), 0) FROM sale_items WHERE sale_id = ? AND service_id = ? "
                    + "AND UPPER(COALESCE(service_type, '')) <> 'PRODUCT'", Long.class, saleId, e.getKey());
            if (soldQty == null || soldQty <= 0) continue;
            reversals.add(new CommissionApi.Reversal(e.getKey(),
                    BigDecimal.valueOf(e.getValue()).divide(BigDecimal.valueOf(soldQty), 6, RoundingMode.HALF_UP)));
        }
        commissions.reverseSaleCommissions(businessId, saleId, reversals);
    }

    /** One refunded line: a sale item and how many of it. */
    public record LineRequest(Object saleItemId, Integer quantity) {}

    /**
     * The caller is taken from the authenticated request, so no staff id is accepted here.
     * {@code giftCardCode} is used only for a GIFT_CARD refund.
     */
    public record RefundRequest(List<LineRequest> lines, BigDecimal amount, String method, String reason,
                                String giftCardCode) {}

    private record LineRefund(long saleItemId, int quantity, BigDecimal amount, String serviceType, Long productId) {}
}
