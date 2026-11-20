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

/**
 * What booqi owes salons for wallet payments. Manual payout for now: an admin pays the salon by
 * bank transfer outside the system and marks the batch paid here. A refund adds a negative row,
 * so it nets against what is still pending or, after a payout, against the next one.
 */
@Service
public class SettlementService {

    private final JdbcTemplate jdbc;
    private final WalletFlag flag;

    public SettlementService(JdbcTemplate jdbc, WalletFlag flag) {
        this.jdbc = jdbc;
        this.flag = flag;
    }

    private static BigDecimal pct(BigDecimal gross, BigDecimal percent) {
        return gross.multiply(percent).divide(new BigDecimal("100"), 2, RoundingMode.HALF_UP);
    }

    @Transactional
    public void createPayable(long businessId, long txnId, Long saleId, BigDecimal gross) {
        BigDecimal percent = flag.commissionPercent();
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
        out.put("items", jdbc.queryForList("SELECT id, kind, sale_id, gross_amount, commission_percent, commission_amount, "
                + "net_amount, status, created_at, paid_at FROM settlement_items WHERE business_id = ? AND status <> 'VOID' "
                + "ORDER BY id DESC LIMIT 50", businessId));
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
                + "MAX(s.paid_at) AS last_paid_at "
                + "FROM settlement_items s JOIN businesses b ON b.id = s.business_id "
                + "WHERE s.status <> 'VOID' GROUP BY b.id, b.public_id, b.name "
                + "ORDER BY pending DESC, b.name");
    }

    public List<Map<String, Object>> itemsFor(long businessId) {
        return jdbc.queryForList("SELECT id, kind, sale_id, gross_amount, commission_percent, commission_amount, net_amount, "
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
