package com.booksy.payment.money;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * What the platform owes a salon, when it lands, and what came off on the way.
 *
 * <p>Money customers paid online sits with the platform until it is paid out. The salon
 * could see the bookings and could see the takings, and had no way to answer the only
 * question that matters at the end of the month: what is arriving in the bank, and why is
 * it not the same as what the customers paid.
 *
 * <p>A payout is one week of online payments, less the refunds issued in that week, less
 * the platform's fee, arriving a few days after the week closes. Every one of those three
 * numbers gets its own line, because "we deducted something" is what makes a salon
 * distrust a platform.
 */
@Service
public class PayoutService {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    private final JdbcTemplate jdbc;

    public PayoutService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ------------------------------------------------------------------
    // What the salon sees
    // ------------------------------------------------------------------

    /** The payouts page: the next one, the ones already sent, and the running balance. */
    public Map<String, Object> overview(long businessId) {
        Map<String, Object> out = new LinkedHashMap<>();

        String currency = jdbc.query("SELECT currency FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, businessId);
        out.put("currency", currency);
        out.put("feePercent", feePercent(businessId));
        out.put("bank", jdbc.queryForMap(
                "SELECT payout_iban, payout_account_name, payout_day_of_week FROM businesses WHERE id = ?",
                businessId));

        // Everything taken online that no batch has claimed yet. This is the number a
        // salon owner actually looks for, and it never existed anywhere before.
        LocalDate today = LocalDate.now();
        LocalDate periodStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
        Map<String, Object> pending = compute(businessId, periodStart, today);
        pending.put("periodStart", periodStart);
        pending.put("periodEnd", today);
        pending.put("expectedOn", expectedOn(businessId, today));
        out.put("pending", pending);

        out.put("batches", jdbc.queryForList(
                "SELECT id, period_start, period_end, currency, gross_amount, refund_amount, fee_amount, "
                + "net_amount, status, expected_on, paid_at, reference "
                + "FROM payout_batches WHERE business_id = ? ORDER BY period_start DESC LIMIT 52", businessId));

        out.put("totals", jdbc.queryForMap(
                "SELECT COALESCE(SUM(net_amount) FILTER (WHERE status = 'PAID'), 0) AS paid, "
                + "COALESCE(SUM(net_amount) FILTER (WHERE status IN ('PENDING','IN_TRANSIT')), 0) AS on_the_way, "
                + "COALESCE(SUM(fee_amount), 0) AS fees "
                + "FROM payout_batches WHERE business_id = ?", businessId));

        return out;
    }

    /** One payout, line by line — every booking in it, every refund, the fee. */
    public Map<String, Object> batch(long businessId, long batchId) {
        Map<String, Object> batch;
        try {
            batch = jdbc.queryForMap(
                    "SELECT * FROM payout_batches WHERE id = ? AND business_id = ?", batchId, businessId);
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such payout");
        }
        Map<String, Object> out = new LinkedHashMap<>(batch);
        out.put("items", jdbc.queryForList(
                "SELECT id, (SELECT ap.public_id FROM appointments ap WHERE ap.id = payout_items.booking_id) AS booking_id, refund_id, kind, description, amount, occurred_on "
                + "FROM payout_items WHERE batch_id = ? ORDER BY occurred_on, id", batchId));
        return out;
    }

    // ------------------------------------------------------------------
    // Building one
    // ------------------------------------------------------------------

    /**
     * Close a period into a batch. Re-running the same period rebuilds it, so a late
     * refund landing before the money is sent is picked up; once the batch is PAID it is
     * frozen, because rewriting a payout that has already reached a bank is a lie.
     */
    @Transactional
    public Map<String, Object> closePeriod(long businessId, LocalDate periodStart, LocalDate periodEnd) {
        List<Map<String, Object>> existing = jdbc.queryForList(
                "SELECT id, status FROM payout_batches WHERE business_id = ? AND period_start = ? AND period_end = ?",
                businessId, periodStart, periodEnd);
        Long batchId = null;
        if (!existing.isEmpty()) {
            String status = String.valueOf(existing.get(0).get("status"));
            if ("PAID".equals(status)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "That payout has already been paid");
            }
            batchId = ((Number) existing.get(0).get("id")).longValue();
            jdbc.update("DELETE FROM payout_items WHERE batch_id = ?", batchId);
        }

        Map<String, Object> totals = compute(businessId, periodStart, periodEnd);
        String currency = jdbc.query("SELECT currency FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, businessId);
        LocalDate expectedOn = expectedOn(businessId, periodEnd);

        if (batchId == null) {
            batchId = jdbc.queryForObject(
                    "INSERT INTO payout_batches (business_id, period_start, period_end, currency, gross_amount, "
                    + "refund_amount, fee_amount, net_amount, expected_on) VALUES (?,?,?,?,?,?,?,?,?) RETURNING id",
                    Long.class, businessId, periodStart, periodEnd, currency,
                    totals.get("gross"), totals.get("refunds"), totals.get("fee"), totals.get("net"), expectedOn);
        } else {
            jdbc.update(
                    "UPDATE payout_batches SET currency = ?, gross_amount = ?, refund_amount = ?, fee_amount = ?, "
                    + "net_amount = ?, expected_on = ? WHERE id = ?",
                    currency, totals.get("gross"), totals.get("refunds"), totals.get("fee"),
                    totals.get("net"), expectedOn, batchId);
        }

        writeItems(businessId, batchId, periodStart, periodEnd, (BigDecimal) totals.get("fee"));
        return batch(businessId, batchId);
    }

    /** Marking one sent. The platform side does this; the salon only reads it. */
    @Transactional
    public Map<String, Object> markStatus(long businessId, long batchId, String status, String reference) {
        String next = status != null ? status.toUpperCase() : "";
        if (!List.of("PENDING", "IN_TRANSIT", "PAID", "FAILED").contains(next)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown payout status: " + status);
        }
        int rows = jdbc.update(
                "UPDATE payout_batches SET status = ?, reference = COALESCE(?, reference), "
                + "paid_at = CASE WHEN ? = 'PAID' THEN NOW() ELSE paid_at END "
                + "WHERE id = ? AND business_id = ?", next, reference, next, batchId, businessId);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such payout");
        }
        return batch(businessId, batchId);
    }

    // ------------------------------------------------------------------
    // The arithmetic
    // ------------------------------------------------------------------

    /**
     * Gross, refunds, fee and net for a window.
     *
     * <p>Gross is money that actually moved through the platform: a booking marked paid,
     * or a deposit taken. Cash and card-terminal sales rung up at the till never reach the
     * platform, so they are not in a payout and must not appear here.
     */
    private Map<String, Object> compute(long businessId, LocalDate from, LocalDate to) {
        BigDecimal gross = nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN payment_status = 'PAID' THEN COALESCE(price, 0) "
                + "ELSE COALESCE(deposit_amount, 0) END), 0) FROM appointments "
                + "WHERE business_id = ? AND appointment_date BETWEEN ? AND ? "
                + "AND (payment_status = 'PAID' OR deposit_paid = TRUE)",
                BigDecimal.class, businessId, from, to));

        BigDecimal refunds = nz(jdbc.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM refunds "
                + "WHERE business_id = ? AND created_at::date BETWEEN ? AND ? AND status = 'COMPLETED'",
                BigDecimal.class, businessId, from, to));

        BigDecimal fee = gross.subtract(refunds).max(BigDecimal.ZERO)
                .multiply(feePercent(businessId)).divide(HUNDRED, 2, RoundingMode.HALF_UP);
        BigDecimal net = gross.subtract(refunds).subtract(fee);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("gross", gross);
        out.put("refunds", refunds);
        out.put("fee", fee);
        out.put("net", net);
        return out;
    }

    private void writeItems(long businessId, long batchId, LocalDate from, LocalDate to, BigDecimal fee) {
        jdbc.update(
                "INSERT INTO payout_items (batch_id, booking_id, kind, description, amount, occurred_on) "
                + "SELECT ?, a.id, 'SALE', "
                + "  CASE WHEN a.payment_status = 'PAID' THEN 'Booking ' || LEFT(a.public_id::text, 8) "
                + "       ELSE 'Deposit on booking ' || LEFT(a.public_id::text, 8) END, "
                + "  CASE WHEN a.payment_status = 'PAID' THEN COALESCE(a.price, 0) ELSE COALESCE(a.deposit_amount, 0) END, "
                + "  a.appointment_date "
                + "FROM appointments a WHERE a.business_id = ? AND a.appointment_date BETWEEN ? AND ? "
                + "AND (a.payment_status = 'PAID' OR a.deposit_paid = TRUE)",
                batchId, businessId, from, to);

        jdbc.update(
                "INSERT INTO payout_items (batch_id, booking_id, refund_id, kind, description, amount, occurred_on) "
                + "SELECT ?, r.booking_id, r.id, 'REFUND', "
                + "  COALESCE('Refund: ' || r.reason, 'Refund'), -r.amount, r.created_at::date "
                + "FROM refunds r WHERE r.business_id = ? AND r.created_at::date BETWEEN ? AND ? AND r.status = 'COMPLETED'",
                batchId, businessId, from, to);

        if (fee != null && fee.signum() > 0) {
            jdbc.update(
                    "INSERT INTO payout_items (batch_id, kind, description, amount, occurred_on) VALUES (?,?,?,?,?)",
                    batchId, "FEE", "Platform fee " + feePercent(businessId).stripTrailingZeros().toPlainString() + "%",
                    fee.negate(), to);
        }
    }

    /** The salon's negotiated rate when it has one, otherwise the platform default. */
    private BigDecimal feePercent(long businessId) {
        BigDecimal own = jdbc.query("SELECT platform_fee_percent FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getBigDecimal(1) : null, businessId);
        if (own != null) {
            return own;
        }
        String global = jdbc.query("SELECT value FROM platform_settings WHERE key = 'payouts.fee_percent'",
                rs -> rs.next() ? rs.getString(1) : null);
        try {
            return global != null ? new BigDecimal(global.trim()) : BigDecimal.ZERO;
        } catch (NumberFormatException e) {
            return BigDecimal.ZERO;
        }
    }

    private LocalDate expectedOn(long businessId, LocalDate periodEnd) {
        String delay = jdbc.query("SELECT value FROM platform_settings WHERE key = 'payouts.delay_days'",
                rs -> rs.next() ? rs.getString(1) : null);
        int days;
        try {
            days = delay != null ? Integer.parseInt(delay.trim()) : 3;
        } catch (NumberFormatException e) {
            days = 3;
        }
        return periodEnd.plusDays(days);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
