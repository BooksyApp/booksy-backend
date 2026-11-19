package com.booksy.payment.money;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The cash drawer.
 *
 * <p>The till recorded what it took and nothing ever counted the notes against it. That
 * one check is what catches both a mistyped total and a hand in the drawer, and every
 * salon that handles cash does it at the end of the day whether the software helps or not.
 *
 * <p>Expected cash is the opening float, plus cash taken, plus paid in, minus paid out.
 * The variance is stored rather than derived, because a sale corrected next week must not
 * silently change a variance a manager already signed off.
 */
@Service
public class CashDrawerService {

    private final JdbcTemplate jdbc;

    public CashDrawerService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The session the till should be ringing into, or null when the drawer is shut. */
    public Map<String, Object> current(long businessId) {
        List<Map<String, Object>> open = jdbc.queryForList(
                "SELECT * FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN' "
                + "ORDER BY opened_at DESC LIMIT 1", businessId);
        if (open.isEmpty()) {
            return null;
        }
        Map<String, Object> session = new LinkedHashMap<>(open.get(0));
        long id = ((Number) session.get("id")).longValue();
        session.put("expected", expected(businessId, id));
        session.put("movements", movements(id));
        return session;
    }

    @Transactional
    public Map<String, Object> open(long businessId, BigDecimal openingFloat, Long staffId) {
        Integer already = jdbc.queryForObject(
                "SELECT COUNT(*) FROM cash_drawer_sessions WHERE business_id = ? AND status = 'OPEN'",
                Integer.class, businessId);
        if (already != null && already > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "The drawer is already open. Close it before opening another.");
        }
        Long id = jdbc.queryForObject(
                "INSERT INTO cash_drawer_sessions (business_id, opened_by, opening_float) VALUES (?,?,?) RETURNING id",
                Long.class, businessId, staffId, openingFloat != null ? openingFloat : BigDecimal.ZERO);
        return jdbc.queryForMap("SELECT * FROM cash_drawer_sessions WHERE id = ?", id);
    }

    /**
     * Close and reconcile. {@code countedCash} is what the person counted; everything else
     * is worked out and frozen here.
     */
    @Transactional
    public Map<String, Object> close(long businessId, long sessionId, BigDecimal countedCash,
                                     Long staffId, String notes) {
        Map<String, Object> session;
        try {
            session = jdbc.queryForMap(
                    "SELECT * FROM cash_drawer_sessions WHERE id = ? AND business_id = ?", sessionId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such drawer session");
        }
        if (!"OPEN".equals(String.valueOf(session.get("status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That drawer session is already closed");
        }

        BigDecimal expected = expected(businessId, sessionId);
        BigDecimal counted = countedCash != null ? countedCash : BigDecimal.ZERO;
        BigDecimal variance = counted.subtract(expected);

        jdbc.update(
                "UPDATE cash_drawer_sessions SET status = 'CLOSED', closed_at = NOW(), closed_by = ?, "
                + "expected_cash = ?, counted_cash = ?, variance = ?, notes = ? WHERE id = ?",
                staffId, expected, counted, variance, notes, sessionId);

        Map<String, Object> out = jdbc.queryForMap("SELECT * FROM cash_drawer_sessions WHERE id = ?", sessionId);
        out.put("movements", movements(sessionId));
        return out;
    }

    /** A float top-up, paying a supplier out of the till, a cash tip handed over. */
    @Transactional
    public Map<String, Object> move(long businessId, long sessionId, String direction,
                                    BigDecimal amount, String reason, Long staffId) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A movement needs an amount");
        }
        String dir = "OUT".equalsIgnoreCase(direction) ? "OUT" : "IN";
        Integer open = jdbc.queryForObject(
                "SELECT COUNT(*) FROM cash_drawer_sessions WHERE id = ? AND business_id = ? AND status = 'OPEN'",
                Integer.class, sessionId, businessId);
        if (open == null || open == 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "The drawer is not open");
        }
        jdbc.update(
                "INSERT INTO cash_drawer_movements (session_id, business_id, direction, amount, reason, created_by) "
                + "VALUES (?,?,?,?,?,?)", sessionId, businessId, dir, amount, reason, staffId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("sessionId", sessionId);
        out.put("direction", dir);
        out.put("amount", amount);
        out.put("expected", expected(businessId, sessionId));
        return out;
    }

    public List<Map<String, Object>> history(long businessId, int limit) {
        return jdbc.queryForList(
                "SELECT id, opened_at, closed_at, opening_float, expected_cash, counted_cash, variance, status, notes "
                + "FROM cash_drawer_sessions WHERE business_id = ? ORDER BY opened_at DESC LIMIT ?",
                businessId, Math.min(Math.max(limit, 1), 200));
    }

    /**
     * What should be in the drawer.
     *
     * <p>Cash taken counts split tenders as well as whole-sale cash: a bill settled half
     * on a card and half in notes puts only the notes in the drawer, and the till has been
     * able to record that since split payments were added.
     */
    private BigDecimal expected(long businessId, long sessionId) {
        BigDecimal opening = jdbc.queryForObject(
                "SELECT COALESCE(opening_float, 0) FROM cash_drawer_sessions WHERE id = ?", BigDecimal.class, sessionId);

        BigDecimal takings = jdbc.queryForObject(
                "SELECT COALESCE(SUM(cash), 0) FROM ("
                // FG-W6-08: a refunded sale stays in the takings (its cash was taken). The cash handed
                // back is an OUT movement, so the negative refund tender rows are left out here.
                + "  SELECT COALESCE(p.amount, 0) AS cash FROM sale_payments p JOIN sales s ON s.id = p.sale_id "
                + "   WHERE s.drawer_session_id = ? AND s.status IN ('COMPLETED', 'REFUNDED') AND p.method = 'CASH'"
                + "   AND p.amount > 0"
                + "  UNION ALL "
                + "  SELECT COALESCE(s.total, 0) FROM sales s WHERE s.drawer_session_id = ? "
                + "   AND s.status IN ('COMPLETED', 'REFUNDED') AND s.payment_method = 'CASH' "
                + "   AND NOT EXISTS (SELECT 1 FROM sale_payments p WHERE p.sale_id = s.id)"
                + ") q", BigDecimal.class, sessionId, sessionId);

        BigDecimal in = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount) FILTER (WHERE direction = 'IN'), 0) "
                + "- COALESCE(SUM(amount) FILTER (WHERE direction = 'OUT'), 0) "
                + "FROM cash_drawer_movements WHERE session_id = ?", BigDecimal.class, sessionId);

        // A cash tip is rung up with the sale but handed to the stylist on the spot — TipService
        // records it as paid out the moment it is taken. Counting it as still in the drawer
        // made every closing day with a cash tip show a shortfall of exactly the tips.
        BigDecimal cashTipsHandedOver = jdbc.queryForObject(
                "SELECT COALESCE(SUM(t.amount), 0) FROM sale_tips t JOIN sales s ON s.id = t.sale_id "
                + "WHERE s.drawer_session_id = ? AND s.status IN ('COMPLETED', 'REFUNDED') AND t.method = 'CASH' AND t.paid_out",
                BigDecimal.class, sessionId);

        return nz(opening).add(nz(takings)).add(nz(in)).subtract(nz(cashTipsHandedOver));
    }

    private List<Map<String, Object>> movements(long sessionId) {
        return jdbc.queryForList(
                "SELECT id, direction, amount, reason, created_at FROM cash_drawer_movements "
                + "WHERE session_id = ? ORDER BY created_at", sessionId);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
