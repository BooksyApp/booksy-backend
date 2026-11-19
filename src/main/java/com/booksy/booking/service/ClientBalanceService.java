package com.booksy.booking.service;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * FG-W6-07: a client's balance. A till sale can leave part of its total unpaid; that rest is
 * recorded as a DEBT row and shown on the client card. Settling takes money back as a
 * SETTLEMENT row. Balance = sum(DEBT) - sum(SETTLEMENT), always computed, never stored.
 */
@Service
public class ClientBalanceService {

    private static final BigDecimal CENT = new BigDecimal("0.01");

    private final JdbcTemplate jdbc;

    public ClientBalanceService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Called from the till, inside the sale's transaction. */
    public void recordDebt(int businessId, long clientId, long saleId, BigDecimal amount) {
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, sale_id) "
                + "VALUES (?, ?, 'DEBT', ?, ?)", businessId, clientId, amount, saleId);
    }

    /** Debt-side kinds add to what the client owes, credit-side kinds take away from it. */
    private static final String NET_SQL =
            "SELECT COALESCE(SUM(CASE WHEN kind IN ('DEBT', 'SPEND', 'TOPUP_REFUND') THEN amount ELSE -amount END), 0) "
            + "FROM client_balance_entries WHERE client_id = ?";

    private BigDecimal net(long clientId) {
        BigDecimal v = jdbc.queryForObject(NET_SQL, BigDecimal.class, clientId);
        return v == null ? BigDecimal.ZERO.setScale(2) : v.setScale(2);
    }

    /** What the client owes the salon: debt net of any wallet credit, never negative. */
    public BigDecimal outstanding(long clientId) {
        return net(clientId).max(BigDecimal.ZERO).setScale(2);
    }

    /** FG-W6-06: wallet credit the client can spend, never negative. */
    public BigDecimal credit(long clientId) {
        return net(clientId).negate().max(BigDecimal.ZERO).setScale(2);
    }

    /** Credit minus debt: positive is credit, negative is debt. */
    public BigDecimal balance(long clientId) {
        return net(clientId).negate();
    }

    /** A paid top-up lands as credit. The caller (the verified webhook) makes sure it runs once. */
    public void creditTopUp(long businessId, long clientId, long topUpId, BigDecimal amount) {
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, method, topup_id) "
                + "VALUES (?, ?, 'TOPUP', ?, 'ONLINE', ?)", businessId, clientId, amount, topUpId);
    }

    /**
     * Spend wallet credit at the till or at online checkout. The wallet never goes below zero this
     * way: the client row is locked, and spending more than the credit is refused. Going negative is
     * only possible through {@link #recordDebt}, the till's "leave a shortfall on the account".
     */
    @Transactional
    public void spendCredit(long businessId, long clientId, BigDecimal amount, Long saleId, Long shopOrderId) {
        if (amount == null || amount.compareTo(CENT) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be positive");
        }
        lockClient(businessId, clientId);
        BigDecimal credit = credit(clientId);
        if (amount.compareTo(credit) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The wallet holds " + credit + ", which is less than " + amount);
        }
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, method, sale_id, "
                + "shop_order_id) VALUES (?, ?, 'SPEND', ?, 'WALLET', ?, ?)",
                businessId, clientId, amount, saleId, shopOrderId);
    }

    /** Puts spent credit back (a cancelled or expired shop order that had been paid from the wallet). */
    @Transactional
    public void returnCredit(long businessId, long clientId, BigDecimal amount, Long shopOrderId) {
        if (amount == null || amount.signum() <= 0) return;
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, method, shop_order_id) "
                + "VALUES (?, ?, 'SPEND_RETURN', ?, 'WALLET', ?)", businessId, clientId, amount, shopOrderId);
    }

    /**
     * Takes the unused part of a top-up back out of the wallet, after the provider refund went
     * through. Capped by the credit still there: money already spent cannot be refunded.
     */
    @Transactional
    public void debitTopUpRefund(long businessId, long clientId, long topUpId, BigDecimal amount) {
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, method, topup_id) "
                + "VALUES (?, ?, 'TOPUP_REFUND', ?, 'ONLINE', ?)", businessId, clientId, amount, topUpId);
    }

    /** Serialises everything that moves one client's money; the row is the lock. */
    public void lockClient(long businessId, long clientId) {
        Long id = jdbc.query("SELECT id FROM clients WHERE id = ? AND business_id = ? FOR UPDATE",
                rs -> rs.next() ? rs.getLong(1) : null, clientId, businessId);
        if (id == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
    }

    @Transactional
    public Map<String, Object> settle(long clientId, BigDecimal amount, String method, String note) {
        Integer businessId = jdbc.query("SELECT business_id FROM clients WHERE id = ?",
                rs -> rs.next() ? rs.getInt(1) : null, clientId);
        if (businessId == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Client not found");
        if (amount == null || amount.compareTo(CENT) < 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be positive");
        }
        BigDecimal owed = outstanding(clientId);
        if (amount.compareTo(owed) > 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Amount " + amount + " is more than the balance " + owed);
        }
        String m = method == null || method.isBlank() ? "CASH" : method.trim().toUpperCase();
        String cleanNote = note == null || note.isBlank() ? null : note.trim();
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, method, note) "
                + "VALUES (?, ?, 'SETTLEMENT', ?, ?, ?)", businessId, clientId, amount, m, cleanNote);
        if ("CASH".equals(m)) {
            // FG-W6-08: cash taken against a debt goes into the open drawer, as a cash sale does.
            Long session = jdbc.query(
                    "SELECT id FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN' "
                    + "ORDER BY opened_at DESC LIMIT 1",
                    rs -> rs.next() ? rs.getLong(1) : null, businessId);
            if (session != null) {
                jdbc.update("INSERT INTO cash_drawer_movements (session_id, business_id, direction, amount, reason) "
                        + "VALUES (?, ?, 'IN', ?, ?)", session, businessId, amount,
                        "Debt settlement" + (cleanNote == null ? "" : ": " + cleanNote));
            }
        }
        return summary(clientId);
    }

    public Map<String, Object> summary(long clientId) {
        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT kind, amount, sale_id, method, note, created_at FROM client_balance_entries "
                + "WHERE client_id = ? ORDER BY created_at DESC, id DESC LIMIT 50", clientId);
        BigDecimal balance = balance(clientId);
        return Map.of("outstanding", outstanding(clientId), "credit", credit(clientId), "balance", balance,
                "entries", entries);
    }
}
