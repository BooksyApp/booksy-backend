package com.booksy.growth.service;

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
 * #300: per-business loyalty points.
 *
 * Earn: {@code businesses.loyalty_points_per_unit} points per whole currency unit
 * spent on a completed sale, defaulting to {@link #DEFAULT_POINTS_PER_UNIT} = 1.
 * Redeem: a fixed {@link #POINTS_PER_CURRENCY_UNIT} = 100 points buys 1.00 of
 * discount. Every change is written to {@code loyalty_ledger}.
 */
@Service
public class LoyaltyService {

    public static final long DEFAULT_POINTS_PER_UNIT = 1L;
    public static final long POINTS_PER_CURRENCY_UNIT = 100L;

    private final JdbcTemplate jdbc;

    public LoyaltyService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The account id for (business, client), created with a zero balance if absent. */
    @Transactional
    public long accountId(long businessId, long clientId) {
        Long id = jdbc.query(
                "SELECT id FROM loyalty_accounts WHERE business_id = ? AND client_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, businessId, clientId);
        if (id != null) return id;
        return jdbc.queryForObject(
                "INSERT INTO loyalty_accounts (business_id, client_id) VALUES (?, ?) "
                + "ON CONFLICT (business_id, client_id) DO UPDATE SET updated_at = NOW() RETURNING id",
                Long.class, businessId, clientId);
    }

    @Transactional(readOnly = true)
    public long balance(long businessId, long clientId) {
        Long b = jdbc.query(
                "SELECT points_balance FROM loyalty_accounts WHERE business_id = ? AND client_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, businessId, clientId);
        return b == null ? 0L : b;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> ledger(long businessId, long clientId) {
        return jdbc.queryForList(
                "SELECT l.delta, l.reason, l.sale_id, l.appointment_id, l.created_at "
                + "FROM loyalty_ledger l JOIN loyalty_accounts a ON a.id = l.account_id "
                + "WHERE a.business_id = ? AND a.client_id = ? ORDER BY l.created_at DESC LIMIT 200",
                businessId, clientId);
    }

    /** Award points for an amount spent. Returns the points added (0 when amount ≤ 0). */
    @Transactional
    public long earn(long businessId, long clientId, BigDecimal amountSpent, Long saleId, Long appointmentId) {
        if (amountSpent == null || amountSpent.signum() <= 0) return 0L;
        long rate = pointsPerUnit(businessId);
        long points = amountSpent.setScale(0, RoundingMode.DOWN).longValueExact() * rate;
        if (points <= 0) return 0L;
        post(accountId(businessId, clientId), points, "EARN_SALE", saleId, appointmentId);
        return points;
    }

    /** Redeem points for a discount amount. 409 if the balance is short. */
    @Transactional
    public BigDecimal redeem(long businessId, long clientId, long points) {
        if (points <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "points must be positive");
        }
        long acct = accountId(businessId, clientId);
        long bal = balance(businessId, clientId);
        if (bal < points) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Not enough points: have " + bal + ", need " + points);
        }
        post(acct, -points, "REDEEM", null, null);
        return worth(points);
    }

    /** What points are worth in money: {@link #POINTS_PER_CURRENCY_UNIT} points = 1.00. */
    public static BigDecimal worth(long points) {
        return BigDecimal.valueOf(Math.max(0L, points))
                .divide(BigDecimal.valueOf(POINTS_PER_CURRENCY_UNIT), 2, RoundingMode.DOWN);
    }

    /**
     * UX-26: take points off the balance for a booking. The conditional update is the guard
     * against two bookings racing for the same balance. 422 when the balance is short.
     */
    @Transactional
    public void reserveForBooking(long businessId, long clientId, long points, long appointmentId) {
        if (points <= 0) return;
        long acct = accountId(businessId, clientId);
        int rows = jdbc.update("UPDATE loyalty_accounts SET points_balance = points_balance - ?, "
                + "updated_at = NOW() WHERE id = ? AND points_balance >= ?", points, acct, points);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "You do not have " + points + " points at this salon");
        }
        jdbc.update("INSERT INTO loyalty_ledger (account_id, delta, reason, appointment_id) VALUES (?, ?, ?, ?)",
                acct, -points, "RESERVE_BOOKING", appointmentId);
    }

    /**
     * salon-hub #32: credit points that did not come from a sale — a referral payout.
     * Goes through the same ledger + balance write as everything else, so the history
     * stays complete and the reason says where the points came from.
     */
    @Transactional
    public long credit(long businessId, long clientId, long points, String reason) {
        if (points <= 0) return balance(businessId, clientId);
        long accountId = accountId(businessId, clientId);
        post(accountId, points, reason, null, null);
        return balance(businessId, clientId);
    }

    private long pointsPerUnit(long businessId) {
        BigDecimal r = jdbc.query("SELECT loyalty_points_per_unit FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : null, businessId);
        return r == null ? DEFAULT_POINTS_PER_UNIT : Math.max(0L, r.setScale(0, RoundingMode.DOWN).longValueExact());
    }

    private void post(long accountId, long delta, String reason, Long saleId, Long appointmentId) {
        jdbc.update("INSERT INTO loyalty_ledger (account_id, delta, reason, sale_id, appointment_id) "
                + "VALUES (?, ?, ?, ?, ?)", accountId, delta, reason, saleId, appointmentId);
        jdbc.update("UPDATE loyalty_accounts SET points_balance = points_balance + ?, updated_at = NOW() "
                + "WHERE id = ?", delta, accountId);
    }

    /**
     * The stamp card: N paid visits earn one free service.
     *
     * Separate from points-per-spend because it answers a different question — points
     * reward how much someone spends, stamps reward how often they come back. A salon can
     * run either, both, or neither.
     *
     * @return the number of rewards the client now has waiting
     */
    @org.springframework.transaction.annotation.Transactional
    public int recordVisit(long businessId, long clientId) {
        Integer needed = jdbc.query("SELECT loyalty_visits_for_reward FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Integer) rs.getObject(1) : null, businessId);
        if (needed == null || needed <= 0) return 0;   // salon does not run a stamp card

        long accountId = accountId(businessId, clientId);
        jdbc.update("UPDATE loyalty_accounts SET visits_count = visits_count + 1 WHERE id = ?", accountId);
        // A loop rather than one division: a salon can shorten the card mid-life, and a
        // client sitting on 12 visits against a new threshold of 5 is owed two rewards,
        // not one.
        while (true) {
            Integer visits = jdbc.queryForObject(
                    "SELECT visits_count FROM loyalty_accounts WHERE id = ?", Integer.class, accountId);
            if (visits == null || visits < needed) break;
            jdbc.update("UPDATE loyalty_accounts SET visits_count = visits_count - ?, "
                    + "rewards_available = rewards_available + 1 WHERE id = ?", needed, accountId);
        }
        Integer available = jdbc.queryForObject(
                "SELECT rewards_available FROM loyalty_accounts WHERE id = ?", Integer.class, accountId);
        return available == null ? 0 : available;
    }

    /** How the stamp card stands for this client — for the till and the customer app. */
    public Map<String, Object> visitReward(long businessId, long clientId) {
        Integer needed = jdbc.query("SELECT loyalty_visits_for_reward FROM businesses WHERE id = ?",
                rs -> rs.next() ? (Integer) rs.getObject(1) : null, businessId);
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("visitsForReward", needed == null ? 0 : needed);
        if (needed == null || needed <= 0) {
            out.put("visits", 0);
            out.put("rewardsAvailable", 0);
            return out;
        }
        long accountId = accountId(businessId, clientId);
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT visits_count, rewards_available FROM loyalty_accounts WHERE id = ?", accountId);
        out.put("visits", row.get("visits_count"));
        out.put("rewardsAvailable", row.get("rewards_available"));
        return out;
    }

    /**
     * Spends one earned free service.
     *
     * @return true when a reward was available and has been used
     */
    @org.springframework.transaction.annotation.Transactional
    public boolean consumeVisitReward(long businessId, long clientId) {
        long accountId = accountId(businessId, clientId);
        int rows = jdbc.update("UPDATE loyalty_accounts SET rewards_available = rewards_available - 1, "
                + "rewards_used = rewards_used + 1 WHERE id = ? AND rewards_available > 0", accountId);
        return rows > 0;
    }
}
