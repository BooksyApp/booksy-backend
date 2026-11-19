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

    /**
     * FG-W6-05: a card bought online. Issued to the recipient's email, so it shows in their wallet
     * without typing a code, and tied to the order that paid for it.
     *
     * @return the new card's id
     */
    @Transactional
    public long issueOnline(long businessId, BigDecimal amount, String recipientEmail, long orderId) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO gift_cards (business_id, code, initial_amount, balance, issued_to_email, source, order_id) "
                + "VALUES (?, ?, ?, ?, ?, 'ONLINE', ?) RETURNING id",
                Long.class, businessId, newCode(), amount, amount, recipientEmail, orderId);
        return id == null ? 0L : id;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> lookup(String code) {
        try {
            return jdbc.queryForMap("SELECT * FROM gift_cards WHERE code = ?", code);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Gift card not found");
        }
    }

    /** SEC-08: the salon's own card, or 404. */
    @Transactional(readOnly = true)
    public Map<String, Object> lookupForBusiness(String code, long businessId) {
        return get(code, businessId);
    }

    /** SEC-08: spend from a card of {@code businessId} only — another salon's card is 404. */
    @Transactional
    public Map<String, Object> redeem(String code, long businessId, BigDecimal amount) {
        get(code, businessId);
        return redeem(code, amount);
    }

    /** Spend {@code amount} off the card; returns the card with its new balance. 409 if short/void/expired. */
    @Transactional
    public Map<String, Object> redeem(String code, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amount must be positive");
        }
        // Locked: read-then-write without it let two payments made at the same moment both
        // see 100 and both spend it.
        Map<String, Object> card = lockForUpdate(code);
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

    private Map<String, Object> lockForUpdate(String code) {
        try {
            return jdbc.queryForMap("SELECT * FROM gift_cards WHERE code = ? FOR UPDATE", code);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Gift card not found");
        }
    }

    /**
     * A card the customer can pay a booking at {@code businessId} with: it exists, belongs
     * to that salon, is active, has not expired and has money on it. Checked when the
     * booking is made — a made-up code used to be accepted and only failed at the till.
     *
     * @return the balance
     */
    @Transactional(readOnly = true)
    public BigDecimal requireUsable(long businessId, String code) {
        Map<String, Object> card;
        try {
            card = jdbc.queryForMap("SELECT * FROM gift_cards WHERE code = ?", code);
        } catch (EmptyResultDataAccessException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "There is no gift card with that code.");
        }
        Object owner = card.get("business_id");
        if (owner == null || ((Number) owner).longValue() != businessId) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That gift card is for another salon and can only be spent there.");
        }
        if (!"ACTIVE".equals(String.valueOf(card.get("status")))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "That gift card is " + String.valueOf(card.get("status")).toLowerCase() + ".");
        }
        if (card.get("expires_at") instanceof java.sql.Timestamp ts
                && ts.toLocalDateTime().isBefore(LocalDateTime.now())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That gift card has expired.");
        }
        BigDecimal balance = (BigDecimal) card.get("balance");
        if (balance == null || balance.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That gift card has nothing left on it.");
        }
        return balance;
    }

    /**
     * Take up to {@code max} off the card, whatever it can cover, under a row lock.
     *
     * @return what was taken — 0 if the card emptied between the check and now
     */
    @Transactional
    public BigDecimal chargeUpTo(long businessId, String code, BigDecimal max) {
        if (max == null || max.signum() <= 0) return BigDecimal.ZERO;
        Map<String, Object> card = lockForUpdate(code);
        if (((Number) card.get("business_id")).longValue() != businessId
                || !"ACTIVE".equals(String.valueOf(card.get("status")))) {
            return BigDecimal.ZERO;
        }
        BigDecimal balance = (BigDecimal) card.get("balance");
        BigDecimal take = balance.min(max);
        if (take.signum() <= 0) return BigDecimal.ZERO;
        BigDecimal left = balance.subtract(take);
        jdbc.update("UPDATE gift_cards SET balance = ?, status = ?, updated_at = NOW() WHERE code = ?",
                left, left.signum() == 0 ? "REDEEMED" : "ACTIVE", code);
        return take;
    }

    /** Put {@code amount} back on the card — a cancelled booking that had been paid from it. */
    @Transactional
    public void refund(String code, BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) return;
        lockForUpdate(code);
        jdbc.update("UPDATE gift_cards SET balance = balance + ?, "
                + "status = CASE WHEN status = 'REDEEMED' THEN 'ACTIVE' ELSE status END, "
                + "updated_at = NOW() WHERE code = ?", amount, code);
    }

    /** The customer's own spendable cards at this salon, soonest-expiring first. */
    @Transactional(readOnly = true)
    public java.util.List<String> spendableCodes(long businessId, String email) {
        return jdbc.queryForList(
                "SELECT code FROM gift_cards WHERE business_id = ? AND LOWER(issued_to_email) = LOWER(?) "
                        + "AND status = 'ACTIVE' AND balance > 0 "
                        + "AND (expires_at IS NULL OR expires_at > NOW()) "
                        + "ORDER BY expires_at NULLS LAST, balance ASC",
                String.class, businessId, email);
    }
}
