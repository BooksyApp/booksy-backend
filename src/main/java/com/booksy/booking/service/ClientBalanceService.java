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

    public BigDecimal outstanding(long clientId) {
        BigDecimal v = jdbc.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN kind = 'DEBT' THEN amount ELSE -amount END), 0) "
                + "FROM client_balance_entries WHERE client_id = ?", BigDecimal.class, clientId);
        return v == null ? BigDecimal.ZERO : v.setScale(2);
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
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, method, note) "
                + "VALUES (?, ?, 'SETTLEMENT', ?, ?, ?)", businessId, clientId, amount, m,
                note == null || note.isBlank() ? null : note.trim());
        return summary(clientId);
    }

    public Map<String, Object> summary(long clientId) {
        List<Map<String, Object>> entries = jdbc.queryForList(
                "SELECT kind, amount, sale_id, method, note, created_at FROM client_balance_entries "
                + "WHERE client_id = ? ORDER BY created_at DESC, id DESC LIMIT 50", clientId);
        return Map.of("outstanding", outstanding(clientId), "entries", entries);
    }
}
