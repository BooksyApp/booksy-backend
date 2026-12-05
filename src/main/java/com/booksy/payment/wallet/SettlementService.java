package com.booksy.payment.wallet;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.payment.api.SettlementApi;

/**
 * What booqi owes salons for money it collected itself: wallet payments (source WALLET) and online
 * card payments confirmed by the Stripe webhook (source ONLINE). Manual payout for now: an admin
 * pays the salon by bank transfer outside the system and marks the batch paid here. A refund adds
 * a negative row, so it nets against what is still pending or, after a payout, against the next one.
 *
 * <h2>Commission</h2>
 * Rate = the salon's own {@code businesses.commission_percent_override} if set, else
 * {@code platform.commission_percent}, else the legacy {@code wallet.commission_percent}, else 0.
 * It is read when the payment is booked and frozen on the item. Money is AZN to 0.01 and the
 * commission is {@code gross x percent / 100} rounded HALF_UP to 0.01; net = gross - commission, so
 * the two always add up to the gross. A refund reverses the commission in proportion
 * ({@code refund x commission / gross}, HALF_UP); the refund that empties the payment reverses
 * whatever commission is left, so the pieces never drift from the original. Pay-at-salon money
 * never reaches this class: no item, no commission.
 */
@Service
public class SettlementService implements SettlementApi {

    private final JdbcTemplate jdbc;
    private final WalletFlag flag;

    public SettlementService(JdbcTemplate jdbc, WalletFlag flag) {
        this.jdbc = jdbc;
        this.flag = flag;
    }

    private static BigDecimal pct(BigDecimal gross, BigDecimal percent) {
        return gross.multiply(percent).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
    }

    /** The commission rate that applies to this salon today (see the class comment). */
    public BigDecimal percentFor(long businessId) {
        List<BigDecimal> own = jdbc.queryForList(
                "SELECT commission_percent_override FROM businesses WHERE id = ? AND commission_percent_override IS NOT NULL",
                BigDecimal.class, businessId);
        return own.isEmpty() ? flag.commissionPercent() : own.get(0).setScale(2, RoundingMode.HALF_UP);
    }

    @Override
    @Transactional
    public void recordOnlinePayment(long businessId, Long saleId, String paymentIntent, String paymentRef, BigDecimal gross) {
        if (paymentRef == null || paymentRef.isBlank() || gross == null) return;
        gross = gross.setScale(2, RoundingMode.HALF_UP);
        if (gross.signum() <= 0) return;
        BigDecimal percent = percentFor(businessId);
        BigDecimal commission = pct(gross, percent);
        jdbc.update("INSERT INTO settlement_items (business_id, source, payment_ref, payment_intent, sale_id, kind, "
                + "gross_amount, commission_percent, commission_amount, net_amount) VALUES (?,'ONLINE',?,?,?,'PAYMENT',?,?,?,?) "
                + "ON CONFLICT (kind, payment_ref) WHERE source = 'ONLINE' DO NOTHING",
                businessId, paymentRef, paymentIntent, saleId, gross, percent, commission, gross.subtract(commission));
    }

    @Override
    @Transactional
    public void recordOnlineRefund(String paymentIntent, BigDecimal amount, String refundRef) {
        if (paymentIntent == null || paymentIntent.isBlank() || refundRef == null || refundRef.isBlank()) return;
        List<Map<String, Object>> pay = jdbc.queryForList(
                "SELECT business_id, MIN(sale_id) AS sale_id, MAX(commission_percent) AS percent, SUM(gross_amount) AS gross, "
                + "SUM(commission_amount) AS commission FROM settlement_items WHERE source = 'ONLINE' AND kind = 'PAYMENT' "
                + "AND payment_intent = ? AND status <> 'VOID' GROUP BY business_id", paymentIntent);
        if (pay.isEmpty()) return;   // never produced a payable: paid at the salon, a shop order, a top-up
        Map<String, Object> p = pay.get(0);
        BigDecimal gross = (BigDecimal) p.get("gross");
        BigDecimal commission = (BigDecimal) p.get("commission");
        Map<String, Object> back = jdbc.queryForMap(
                "SELECT COALESCE(SUM(-gross_amount), 0) AS gross, COALESCE(SUM(-commission_amount), 0) AS commission "
                + "FROM settlement_items WHERE source = 'ONLINE' AND kind = 'REFUND' AND payment_intent = ? AND status <> 'VOID'",
                paymentIntent);
        BigDecimal left = gross.subtract((BigDecimal) back.get("gross"));
        if (left.signum() <= 0) return;
        BigDecimal refund = (amount == null ? left : amount.setScale(2, RoundingMode.HALF_UP).min(left));
        if (refund.signum() <= 0) return;
        BigDecimal reversed = refund.compareTo(left) == 0
                ? commission.subtract((BigDecimal) back.get("commission"))
                : refund.multiply(commission).divide(gross, 2, RoundingMode.HALF_UP);
        jdbc.update("INSERT INTO settlement_items (business_id, source, payment_ref, payment_intent, sale_id, kind, "
                + "gross_amount, commission_percent, commission_amount, net_amount) VALUES (?,'ONLINE',?,?,?,'REFUND',?,?,?,?) "
                + "ON CONFLICT (kind, payment_ref) WHERE source = 'ONLINE' DO NOTHING",
                ((Number) p.get("business_id")).longValue(), refundRef, paymentIntent, p.get("sale_id"),
                refund.negate(), p.get("percent"), reversed.negate(), refund.subtract(reversed).negate());
    }

    @Transactional
    public void createPayable(long businessId, long txnId, Long saleId, BigDecimal gross) {
        BigDecimal percent = percentFor(businessId);
        BigDecimal commission = pct(gross, percent);
        jdbc.update("INSERT INTO settlement_items (business_id, wallet_txn_id, sale_id, kind, gross_amount, "
                + "commission_percent, commission_amount, net_amount) VALUES (?,?,?,'PAYMENT',?,?,?,?) "
                + "ON CONFLICT (wallet_txn_id) DO NOTHING",
                businessId, txnId, saleId, gross, percent, commission, gross.subtract(commission));
    }

    /** Offsets {@code refund} of the sale, at the commission rate the original payable used. */
    @Transactional
    public void offset(long businessId, long refundTxnId, long saleId, BigDecimal refund) {
        BigDecimal percent = jdbc.queryForList(
                "SELECT commission_percent FROM settlement_items WHERE sale_id = ? AND kind = 'PAYMENT' "
                + "AND status <> 'VOID' ORDER BY id LIMIT 1", BigDecimal.class, saleId)
                .stream().findFirst().orElse(BigDecimal.ZERO);
        BigDecimal commission = pct(refund, percent);
        jdbc.update("INSERT INTO settlement_items (business_id, wallet_txn_id, sale_id, kind, gross_amount, "
                + "commission_percent, commission_amount, net_amount) VALUES (?,?,?,'REFUND',?,?,?,?) "
                + "ON CONFLICT (wallet_txn_id) DO NOTHING",
                businessId, refundTxnId, saleId, refund.negate(), percent, commission.negate(),
                refund.subtract(commission).negate());
    }

    @Transactional
    public void voidFor(long txnId) {
        jdbc.update("UPDATE settlement_items SET status = 'VOID' WHERE wallet_txn_id = ? AND status = 'PENDING'", txnId);
    }

    @Transactional
    public void linkSale(long txnId, long saleId) {
        jdbc.update("UPDATE settlement_items SET sale_id = ? WHERE wallet_txn_id = ? AND sale_id IS NULL", saleId, txnId);
    }

    public boolean hasItems(long businessId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM settlement_items WHERE business_id = ? AND status <> 'VOID')", Boolean.class, businessId));
    }

    public BigDecimal pending(long businessId) {
        BigDecimal v = jdbc.queryForObject("SELECT COALESCE(SUM(net_amount), 0) FROM settlement_items "
                + "WHERE business_id = ? AND status = 'PENDING'", BigDecimal.class, businessId);
        return v.setScale(2, RoundingMode.HALF_UP);
    }

    /** The salon's own view: pending total, recent lines, recent payouts. */
    public Map<String, Object> forSalon(long businessId) {
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("currency", "AZN");
        out.put("pending", pending(businessId));
        out.put("paidTotal", jdbc.queryForObject("SELECT COALESCE(SUM(net_amount), 0) FROM settlement_items "
                + "WHERE business_id = ? AND status = 'PAID'", BigDecimal.class, businessId));
        out.put("items", jdbc.queryForList("SELECT id, source, kind, sale_id, gross_amount, commission_percent, commission_amount, "
                + "net_amount, status, created_at, paid_at FROM settlement_items WHERE business_id = ? AND status <> 'VOID' "
                + "ORDER BY id DESC LIMIT 50", businessId));
        // Totals over everything booqi collected for the salon (refunds already netted), by source.
        out.put("bySource", jdbc.queryForList("SELECT source, COALESCE(SUM(gross_amount), 0) AS gross, "
                + "COALESCE(SUM(commission_amount), 0) AS commission, COALESCE(SUM(net_amount), 0) AS net, "
                + "COALESCE(SUM(net_amount) FILTER (WHERE status = 'PAID'), 0) AS paid, "
                + "COALESCE(SUM(net_amount) FILTER (WHERE status = 'PENDING'), 0) AS pending "
                + "FROM settlement_items WHERE business_id = ? AND status <> 'VOID' GROUP BY source ORDER BY source", businessId));
        out.put("commissionPercent", percentFor(businessId));
        out.put("batches", jdbc.queryForList("SELECT id, total, item_count, reference, paid_at FROM settlement_batches "
                + "WHERE business_id = ? ORDER BY id DESC LIMIT 20", businessId));
        return out;
    }

    /** Admin: every salon that has wallet payables, pending first. */
    public List<Map<String, Object>> payablesBySalon() {
        return jdbc.queryForList(
                "SELECT b.public_id::text AS business_ref, b.name AS business_name, "
                + "COALESCE(SUM(s.net_amount) FILTER (WHERE s.status = 'PENDING'), 0) AS pending, "
                + "COUNT(*) FILTER (WHERE s.status = 'PENDING') AS pending_items, "
                + "COALESCE(SUM(s.net_amount) FILTER (WHERE s.status = 'PAID'), 0) AS paid_total, "
                + "COALESCE(SUM(s.commission_amount) FILTER (WHERE s.status <> 'VOID'), 0) AS commission_total, "
                + "COALESCE(SUM(s.gross_amount) FILTER (WHERE s.source = 'ONLINE'), 0) AS online_gross, "
                + "COALESCE(SUM(s.gross_amount) FILTER (WHERE s.source = 'WALLET'), 0) AS wallet_gross, "
                + "MAX(s.paid_at) AS last_paid_at "
                + "FROM settlement_items s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.status <> 'VOID' GROUP BY b.id, b.public_id, b.name "
                + "ORDER BY pending DESC, b.name");
    }

    /**
     * The salon's takings split by where the money was collected, for a date range (salon-local
     * dates are the caller's concern). "online" and "wallet" come from the payables ledger, refunds
     * netted; "salon" is what completed sales took in beyond them, never below 0 (a deposit paid
     * online ahead of the visit is part of the sale, so it comes off the till figure). It sits
     * beside the existing revenue charts and is not added to them.
     */
    public Map<String, Object> revenueSplit(long businessId, java.time.LocalDate from, java.time.LocalDate to) {
        java.sql.Timestamp a = java.sql.Timestamp.valueOf(from.atStartOfDay());
        java.sql.Timestamp b = java.sql.Timestamp.valueOf(to.plusDays(1).atStartOfDay());
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        BigDecimal online = BigDecimal.ZERO, wallet = BigDecimal.ZERO, onlineComm = BigDecimal.ZERO, walletComm = BigDecimal.ZERO;
        for (Map<String, Object> r : jdbc.queryForList("SELECT source, SUM(gross_amount) AS gross, SUM(commission_amount) AS commission "
                + "FROM settlement_items WHERE business_id = ? AND status <> 'VOID' AND created_at >= ? AND created_at < ? GROUP BY source",
                businessId, a, b)) {
            if ("ONLINE".equals(r.get("source"))) { online = (BigDecimal) r.get("gross"); onlineComm = (BigDecimal) r.get("commission"); }
            else { wallet = (BigDecimal) r.get("gross"); walletComm = (BigDecimal) r.get("commission"); }
        }
        BigDecimal sales = jdbc.queryForObject("SELECT COALESCE(SUM(total - COALESCE(tip_amount, 0)), 0) FROM sales "
                + "WHERE business_id = ? AND status = 'COMPLETED' AND sale_date >= ? AND sale_date <= ?",
                BigDecimal.class, businessId, java.sql.Date.valueOf(from), java.sql.Date.valueOf(to));
        BigDecimal atSalon = sales.subtract(online).subtract(wallet).max(BigDecimal.ZERO);
        out.put("currency", "AZN");
        out.put("atSalon", atSalon.setScale(2, RoundingMode.HALF_UP));
        out.put("online", online.setScale(2, RoundingMode.HALF_UP));
        out.put("wallet", wallet.setScale(2, RoundingMode.HALF_UP));
        out.put("onlineCommission", onlineComm.setScale(2, RoundingMode.HALF_UP));
        out.put("walletCommission", walletComm.setScale(2, RoundingMode.HALF_UP));
        return out;
    }

    /** Admin: booqi's own revenue = commissions kept, by month and by salon, for a date range. */
    public Map<String, Object> commissionRevenue(java.time.LocalDate from, java.time.LocalDate to) {
        java.sql.Timestamp a = java.sql.Timestamp.valueOf(from.atStartOfDay());
        java.sql.Timestamp b = java.sql.Timestamp.valueOf(to.plusDays(1).atStartOfDay());
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("currency", "AZN");   // settlement is in AZN (same constant as the salon statement above)
        out.put("total", jdbc.queryForObject("SELECT COALESCE(SUM(commission_amount), 0) FROM settlement_items "
                + "WHERE status <> 'VOID' AND created_at >= ? AND created_at < ?", BigDecimal.class, a, b));
        out.put("byPeriod", jdbc.queryForList("SELECT to_char(date_trunc('month', created_at), 'YYYY-MM') AS period, "
                + "COALESCE(SUM(gross_amount), 0) AS gross, COALESCE(SUM(commission_amount), 0) AS commission, "
                + "COALESCE(SUM(commission_amount) FILTER (WHERE source = 'ONLINE'), 0) AS online_commission, "
                + "COALESCE(SUM(commission_amount) FILTER (WHERE source = 'WALLET'), 0) AS wallet_commission "
                + "FROM settlement_items WHERE status <> 'VOID' AND created_at >= ? AND created_at < ? "
                + "GROUP BY 1 ORDER BY 1 DESC", a, b));
        out.put("bySalon", jdbc.queryForList("SELECT b.public_id::text AS business_ref, b.name AS business_name, "
                + "COALESCE(SUM(s.gross_amount), 0) AS gross, COALESCE(SUM(s.commission_amount), 0) AS commission "
                + "FROM settlement_items s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.status <> 'VOID' AND s.created_at >= ? AND s.created_at < ? "
                + "GROUP BY b.id, b.public_id, b.name ORDER BY commission DESC, b.name", a, b));
        return out;
    }

    public List<Map<String, Object>> itemsFor(long businessId) {
        return jdbc.queryForList("SELECT id, source, kind, sale_id, gross_amount, commission_percent, commission_amount, net_amount, "
                + "status, batch_id, created_at, paid_at FROM settlement_items WHERE business_id = ? AND status <> 'VOID' "
                + "ORDER BY id DESC LIMIT 200", businessId);
    }

    /**
     * Marks everything pending for the salon as paid in one batch (the transfer happened outside
     * booqi). Refused when the net is not positive: a negative balance carries to the next payout.
     */
    @Transactional
    public Map<String, Object> markBatchPaid(String actor, long businessId, String reference) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT id, net_amount FROM settlement_items "
                + "WHERE business_id = ? AND status = 'PENDING' FOR UPDATE", businessId);
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> r : rows) total = total.add((BigDecimal) r.get("net_amount"));
        if (rows.isEmpty() || total.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Nothing to pay out");
        }
        Long batch = jdbc.queryForObject("INSERT INTO settlement_batches (business_id, total, item_count, reference, paid_by) "
                + "VALUES (?,?,?,?,?) RETURNING id", Long.class, businessId, total, rows.size(),
                reference == null || reference.isBlank() ? null : reference.trim(), actor);
        Long[] ids = rows.stream().map(r -> ((Number) r.get("id")).longValue()).toArray(Long[]::new);
        jdbc.update("UPDATE settlement_items SET status = 'PAID', batch_id = ?, paid_at = NOW() "
                + "WHERE id = ANY (?) AND status = 'PENDING'", ps -> {
                    ps.setLong(1, batch);
                    ps.setArray(2, ps.getConnection().createArrayOf("bigint", ids));
                });
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, 'wallet.payout', 'business', ?, ?)", actor, String.valueOf(businessId),
                    total + " AZN, batch " + batch + (reference == null ? "" : ", ref " + reference));
        } catch (Exception ignored) {
            // an audit write must never fail the payout it records
        }
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("batchId", batch);
        out.put("total", total);
        out.put("items", rows.size());
        return out;
    }
}
