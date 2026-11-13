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
 * Deposits the salon kept.
 *
 * <p>The rules already said a no-show forfeits the deposit. Nothing wrote down that it
 * had happened, so a salon owner could not answer "how much did no-shows cost us, and
 * how much of that did we keep" — which is the number that decides whether to ask for a
 * deposit at all.
 *
 * <p>Forfeiting is deliberate rather than automatic on the no-show sweep: the customer
 * whose bus broke down gets their money back, and the salon decides which is which.
 */
@Service
public class DepositForfeitService {

    private final JdbcTemplate jdbc;

    public DepositForfeitService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private java.util.UUID publicIdOf(long bookingId) {
        List<java.util.UUID> ids = jdbc.queryForList(
                "SELECT public_id FROM appointments WHERE id = ?", java.util.UUID.class, bookingId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** Bookings whose deposit is sitting there unclaimed, waiting on a decision. */
    public List<Map<String, Object>> eligible(long businessId) {
        return jdbc.queryForList(
                "SELECT a.public_id AS id, a.appointment_date, a.start_time, a.status, a.deposit_amount, "
                + "a.client_name, a.client_phone, s.name AS staff_name "
                + "FROM appointments a LEFT JOIN staff s ON s.id = a.staff_id "
                + "WHERE a.business_id = ? AND a.deposit_paid = TRUE AND a.deposit_forfeited_at IS NULL "
                + "AND COALESCE(a.deposit_amount, 0) > 0 "
                + "AND a.status IN ('NO_SHOW', 'CANCELLED') "
                + "AND a.payment_status IS DISTINCT FROM 'REFUNDED' "
                + "ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT 200", businessId);
    }

    /** Keep the deposit on one booking. */
    @Transactional
    public Map<String, Object> forfeit(long businessId, long bookingId, String reason) {
        Map<String, Object> appt;
        try {
            appt = jdbc.queryForMap(
                    "SELECT id, deposit_amount, deposit_paid, deposit_forfeited_at, payment_status "
                    + "FROM appointments WHERE id = ? AND business_id = ?", bookingId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Booking not found: " + bookingId);
        }
        if (!Boolean.TRUE.equals(appt.get("deposit_paid"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That booking has no deposit to keep");
        }
        if (appt.get("deposit_forfeited_at") != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That deposit is already recorded as kept");
        }
        if ("REFUNDED".equals(String.valueOf(appt.get("payment_status")))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "That booking was refunded — nothing to keep");
        }

        BigDecimal amount = appt.get("deposit_amount") instanceof BigDecimal d ? d : BigDecimal.ZERO;
        jdbc.update(
                "UPDATE appointments SET deposit_forfeited_at = NOW(), deposit_forfeited_amount = ?, "
                + "deposit_forfeit_reason = ?, updated_at = NOW() WHERE id = ?",
                amount, reason, bookingId);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bookingId", publicIdOf(bookingId));
        out.put("amount", amount);
        out.put("reason", reason);
        return out;
    }

    /** Give it back after all — undoes the record, and the refund itself goes through Stripe. */
    @Transactional
    public Map<String, Object> release(long businessId, long bookingId) {
        int rows = jdbc.update(
                "UPDATE appointments SET deposit_forfeited_at = NULL, deposit_forfeited_amount = NULL, "
                + "deposit_forfeit_reason = NULL, updated_at = NOW() WHERE id = ? AND business_id = ? "
                + "AND deposit_forfeited_at IS NOT NULL", bookingId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "That deposit is not recorded as kept");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bookingId", publicIdOf(bookingId));
        out.put("released", true);
        return out;
    }

    /** What was kept, over a window, with the bookings behind it. */
    public Map<String, Object> report(long businessId, String from, String to) {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("totals", jdbc.queryForMap(
                "SELECT COALESCE(SUM(deposit_forfeited_amount), 0) AS kept, COUNT(*) AS bookings "
                + "FROM appointments WHERE business_id = ? AND deposit_forfeited_at IS NOT NULL "
                + "AND (?::date IS NULL OR deposit_forfeited_at::date >= ?::date) "
                + "AND (?::date IS NULL OR deposit_forfeited_at::date <= ?::date)",
                businessId, from, from, to, to));

        // The cost side of the same question: deposits that were never taken on bookings
        // nobody turned up for.
        out.put("uncovered", jdbc.queryForMap(
                "SELECT COUNT(*) AS bookings, COALESCE(SUM(COALESCE(price, 0)), 0) AS lost "
                + "FROM appointments WHERE business_id = ? AND status = 'NO_SHOW' AND deposit_paid = FALSE "
                + "AND (?::date IS NULL OR appointment_date >= ?::date) "
                + "AND (?::date IS NULL OR appointment_date <= ?::date)",
                businessId, from, from, to, to));

        out.put("kept", jdbc.queryForList(
                "SELECT a.public_id AS id, a.appointment_date, a.client_name, a.deposit_forfeited_amount AS amount, "
                + "a.deposit_forfeit_reason AS reason, a.deposit_forfeited_at "
                + "FROM appointments a WHERE a.business_id = ? AND a.deposit_forfeited_at IS NOT NULL "
                + "AND (?::date IS NULL OR a.deposit_forfeited_at::date >= ?::date) "
                + "AND (?::date IS NULL OR a.deposit_forfeited_at::date <= ?::date) "
                + "ORDER BY a.deposit_forfeited_at DESC LIMIT 200",
                businessId, from, from, to, to));

        return out;
    }
}
