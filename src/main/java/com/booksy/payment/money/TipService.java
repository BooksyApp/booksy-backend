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
 * Tips, and who they belong to.
 *
 * <p>{@code sales.tip_amount} has existed since the first migration, which meant a tip
 * was recorded as revenue for the salon. A tip belongs to the person who earned it, and
 * the difference between cash and card matters: a cash tip is already in their hand out
 * of the drawer, a card tip arrived with the payment and is owed to them at payroll.
 * Recording both the same way is how a stylist ends up paid twice or not at all.
 */
@Service
public class TipService {

    private final JdbcTemplate jdbc;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    public TipService(JdbcTemplate jdbc, com.booksy.booking.api.BookingRefs bookingRefs) {
        this.jdbc = jdbc;
        this.bookingRefs = bookingRefs;
    }

    /**
     * Attach a tip to a sale. Cash tips are marked paid out immediately — the money left
     * the drawer at the moment it was rung up, so anything else would owe it twice.
     */
    @Transactional
    public Map<String, Object> record(long businessId, Long saleId, Long bookingId, Long staffId,
                                      BigDecimal amount, String method) {
        if (amount == null || amount.signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "A tip needs an amount");
        }
        String tender = method != null && !method.isBlank() ? method.toUpperCase() : "CARD";
        boolean cash = "CASH".equals(tender);

        // The staff member the tip is for defaults to whoever did the work.
        Long resolvedStaff = staffId;
        if (resolvedStaff == null && saleId != null) {
            resolvedStaff = jdbc.query("SELECT staff_id FROM sales WHERE id = ?",
                    rs -> rs.next() ? (Long) rs.getObject(1) : null, saleId);
        }
        if (resolvedStaff == null && bookingId != null) {
            resolvedStaff = jdbc.query("SELECT staff_id FROM appointments WHERE id = ?",
                    rs -> rs.next() ? (Long) rs.getObject(1) : null, bookingId);
        }

        jdbc.update(
                "INSERT INTO sale_tips (business_id, sale_id, booking_id, staff_id, amount, method, paid_out, paid_out_at) "
                + "VALUES (?,?,?,?,?,?,?,?)",
                businessId, saleId, bookingId, resolvedStaff, amount, tender, cash, cash ? new java.sql.Timestamp(System.currentTimeMillis()) : null);

        // Keep the sale's own total in step, so a receipt and the tip ledger agree.
        if (saleId != null) {
            jdbc.update("UPDATE sales SET tip_amount = COALESCE(tip_amount, 0) + ?, "
                    + "total = COALESCE(total, 0) + ?, updated_at = NOW() WHERE id = ?",
                    amount, amount, saleId);
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("saleId", saleId);
        out.put("bookingId", bookingId == null ? null : bookingRefs.publicIdOf(bookingId));
        out.put("staffId", resolvedStaff);
        out.put("amount", amount);
        out.put("method", tender);
        out.put("paidOut", cash);
        return out;
    }

    /** What each person is owed, and what they have already had. */
    public Map<String, Object> summary(long businessId, String from, String to) {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("totals", jdbc.queryForMap(
                "SELECT COALESCE(SUM(amount), 0) AS total, "
                + "COALESCE(SUM(amount) FILTER (WHERE NOT paid_out), 0) AS outstanding, "
                + "COALESCE(SUM(amount) FILTER (WHERE method = 'CASH'), 0) AS cash, "
                + "COALESCE(SUM(amount) FILTER (WHERE method <> 'CASH'), 0) AS card, "
                + "COUNT(*) AS lines FROM sale_tips WHERE business_id = ? "
                + "AND (?::date IS NULL OR created_at::date >= ?::date) "
                + "AND (?::date IS NULL OR created_at::date <= ?::date)",
                businessId, from, from, to, to));

        out.put("byStaff", jdbc.queryForList(
                "SELECT t.staff_id, s.name AS staff_name, "
                + "COALESCE(SUM(t.amount), 0) AS earned, "
                + "COALESCE(SUM(t.amount) FILTER (WHERE NOT t.paid_out), 0) AS outstanding, "
                + "COUNT(*) AS lines "
                + "FROM sale_tips t LEFT JOIN staff s ON s.id = t.staff_id "
                + "WHERE t.business_id = ? "
                + "AND (?::date IS NULL OR t.created_at::date >= ?::date) "
                + "AND (?::date IS NULL OR t.created_at::date <= ?::date) "
                + "GROUP BY t.staff_id, s.name ORDER BY outstanding DESC, earned DESC",
                businessId, from, from, to, to));

        return out;
    }

    public List<Map<String, Object>> list(long businessId, Long staffId, String from, String to) {
        return jdbc.queryForList(
                "SELECT t.id, t.sale_id, (SELECT ap.public_id FROM appointments ap WHERE ap.id = t.booking_id) AS booking_id, t.staff_id, s.name AS staff_name, "
                + "t.amount, t.method, t.paid_out, t.paid_out_at, t.created_at "
                + "FROM sale_tips t LEFT JOIN staff s ON s.id = t.staff_id "
                + "WHERE t.business_id = ? AND (?::bigint IS NULL OR t.staff_id = ?::bigint) "
                + "AND (?::date IS NULL OR t.created_at::date >= ?::date) "
                + "AND (?::date IS NULL OR t.created_at::date <= ?::date) "
                + "ORDER BY t.created_at DESC LIMIT 500",
                businessId, staffId, staffId, from, from, to, to);
    }

    /** Settle everything outstanding for one person, or for everyone when staffId is null. */
    @Transactional
    public Map<String, Object> payOut(long businessId, Long staffId, String upTo) {
        BigDecimal amount = jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM sale_tips WHERE business_id = ? AND NOT paid_out "
                + "AND (?::bigint IS NULL OR staff_id = ?::bigint) "
                + "AND (?::date IS NULL OR created_at::date <= ?::date)",
                BigDecimal.class, businessId, staffId, staffId, upTo, upTo);

        int lines = jdbc.update(
                "UPDATE sale_tips SET paid_out = TRUE, paid_out_at = NOW() WHERE business_id = ? AND NOT paid_out "
                + "AND (?::bigint IS NULL OR staff_id = ?::bigint) "
                + "AND (?::date IS NULL OR created_at::date <= ?::date)",
                businessId, staffId, staffId, upTo, upTo);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("staffId", staffId);
        out.put("amount", amount != null ? amount : BigDecimal.ZERO);
        out.put("lines", lines);
        return out;
    }
}
