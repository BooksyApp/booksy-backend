package com.booksy.growth.service;

import java.math.BigDecimal;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Map;

import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * #301: gift cards. A card is a prepaid balance scoped to one business. Codes are
 * 16 random hex characters, generated server-side.
 */
@Service
public class GiftCardService {

    private static final SecureRandom RNG = new SecureRandom();
    private final JdbcTemplate jdbc;

    public GiftCardService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Map<String, Object> issue(long businessId, BigDecimal amount, String email, LocalDateTime expiresAt) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        String code = newCode();
        Long id = jdbc.queryForObject(
                "INSERT INTO gift_cards (business_id, code, initial_amount, balance, issued_to_email, expires_at) "
                + "VALUES (?, ?, ?, ?, ?, ?) RETURNING id",
                Long.class, businessId, code, amount, amount, email, expiresAt);
        return get(code, businessId);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> lookup(String code) {
        try {
            return jdbc.queryForMap("SELECT * FROM gift_cards WHERE code = ?", code);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Gift card not found");
        }
    }

    /** Spend {@code amount} off the card; returns the card with its new balance. 409 if short/void/expired. */
    @Transactional
    public Map<String, Object> redeem(String code, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        Map<String, Object> card = lookup(code);
        String status = String.valueOf(card.get("status"));
        Object exp = card.get("expires_at");
        if (!"ACTIVE".equals(status)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Gift card is " + status);
        }
        if (exp instanceof java.sql.Timestamp ts && ts.toLocalDateTime().isBefore(LocalDateTime.now())) {
            jdbc.update("UPDATE gift_cards SET status = 'EXPIRED', updated_at = NOW() WHERE code = ?", code);
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Gift card has expired");
        }
        BigDecimal balance = (BigDecimal) card.get("balance");
        if (balance.compareTo(amount) < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Gift card balance " + balance + " is less than " + amount);
        }
        BigDecimal newBalance = balance.subtract(amount);
        jdbc.update("UPDATE gift_cards SET balance = ?, status = ?, updated_at = NOW() WHERE code = ?",
                newBalance, newBalance.signum() == 0 ? "REDEEMED" : "ACTIVE", code);
        return lookup(code);
    }

    /**
     * Package-private rather than private: the till checks the card belongs to the salon
     * ringing it up before spending from it, and one salon must never spend another's.
     */
    Map<String, Object> get(String code, long businessId) {
        Map<String, Object> c = lookup(code);
        if (((Number) c.get("business_id")).longValue() != businessId) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Gift card not found");
        }
        return c;
    }

    private String newCode() {
        for (int i = 0; i < 5; i++) {
            byte[] b = new byte[8];
            RNG.nextBytes(b);
            String code = HexFormat.of().formatHex(b).toUpperCase();
            Integer exists = jdbc.queryForObject(
                    "SELECT COUNT(*) FROM gift_cards WHERE code = ?", Integer.class, code);
            if (exists == null || exists == 0) return code;
        }
        throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Could not allocate a gift-card code");
    }
}
