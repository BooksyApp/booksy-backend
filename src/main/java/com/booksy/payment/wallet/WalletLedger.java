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
 * The only code that moves wallet money. A movement locks the wallet row, so concurrent requests
 * on one wallet are serial; the idempotency key is checked under that lock, so a retry (or two
 * racing identical requests) books once; a debit larger than the balance is refused, and the
 * table's CHECK (balance >= 0) is the backstop if this code is ever wrong.
 */
@Service
public class WalletLedger {

    public record Applied(long txnId, BigDecimal balanceAfter, boolean replay) {}

    private final JdbcTemplate jdbc;

    public WalletLedger(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The customer's wallet id, created on first use. */
    @Transactional
    public long walletOf(long userId) {
        jdbc.update("INSERT INTO booqi_wallets (user_id) VALUES (?) ON CONFLICT (user_id) DO NOTHING", userId);
        return jdbc.queryForObject("SELECT id FROM booqi_wallets WHERE user_id = ?", Long.class, userId);
    }

    public BigDecimal balance(long walletId) {
        BigDecimal b = jdbc.queryForObject("SELECT balance FROM booqi_wallets WHERE id = ?", BigDecimal.class, walletId);
        return b == null ? BigDecimal.ZERO.setScale(2) : b.setScale(2, RoundingMode.HALF_UP);
    }

    /**
     * @param signed positive credits the wallet, negative debits it
     * @throws ResponseStatusException 409 when a debit exceeds the balance
     */
    @Transactional
    public Applied apply(long walletId, String type, BigDecimal signed, String key, Long businessId, Long saleId,
                         String reference, String reason, String actor) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("idempotency key required");
        if (signed == null || signed.signum() == 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must not be zero");
        }
        BigDecimal amount = signed.setScale(2, RoundingMode.HALF_UP);
        BigDecimal balance = jdbc.queryForObject(
                "SELECT balance FROM booqi_wallets WHERE id = ? FOR UPDATE", BigDecimal.class, walletId);
        List<Map<String, Object>> seen = jdbc.queryForList(
                "SELECT id, wallet_id, balance_after FROM wallet_transactions WHERE idempotency_key = ?", key);
        if (!seen.isEmpty()) {
            Map<String, Object> t = seen.get(0);
            if (((Number) t.get("wallet_id")).longValue() != walletId) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Idempotency key already used");
            }
            return new Applied(((Number) t.get("id")).longValue(), (BigDecimal) t.get("balance_after"), true);
        }
        BigDecimal next = balance.add(amount);
        if (next.signum() < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient wallet balance");
        }
        jdbc.update("UPDATE booqi_wallets SET balance = ?, updated_at = NOW() WHERE id = ?", next, walletId);
        Long id = jdbc.queryForObject(
                "INSERT INTO wallet_transactions (wallet_id, type, amount, balance_after, idempotency_key, "
                + "business_id, sale_id, reference, reason, actor) VALUES (?,?,?,?,?,?,?,?,?,?) RETURNING id",
                Long.class, walletId, type, amount, next, key, businessId, saleId, reference, reason, actor);
        return new Applied(id, next, false);
    }
}
