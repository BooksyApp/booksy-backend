package com.booksy.booking.service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/**
 * A declined card used to be the end of the booking.
 *
 * <p>Nothing retried, nothing told the customer, and the slot went back into the pool as
 * if they had changed their mind — so a customer whose bank flagged a first payment to a
 * new merchant lost their Saturday morning to a problem they would have fixed in thirty
 * seconds.
 *
 * <p>Three things happen instead. The slot is held for a grace window, so fixing the card
 * gets the same time back rather than whatever is left. The customer is told, once, with
 * a link. If the window passes with nothing paid, the booking is released and the attempt
 * is closed as abandoned — silence is an answer too, and the chair cannot be held for ever.
 */
@Service
@Slf4j
public class PaymentRecoveryService {

    private final JdbcTemplate jdbc;
    private final BookingNotificationApi notifications;

    /** How long a slot stays held after a failed payment. */
    @Value("${booking.payment-recovery.hold-minutes:120}")
    private int holdMinutes;

    /** How long after the failure to nudge the customer. */
    @Value("${booking.payment-recovery.retry-minutes:20}")
    private int retryMinutes;

    @Value("${booking.payment-recovery.sweep-enabled:true}")
    private boolean sweepEnabled;

    public PaymentRecoveryService(JdbcTemplate jdbc, BookingNotificationApi notifications) {
        this.jdbc = jdbc;
        this.notifications = notifications;
    }

    /**
     * Record a failure and hold the slot. Called from the Stripe webhook; safe to call
     * more than once for the same booking, which Stripe guarantees will happen.
     */
    @Transactional
    public void recordFailure(long bookingId, String failureCode, String failureMessage) {
        Map<String, Object> appt = appointment(bookingId);
        if (appt == null) {
            log.warn("Payment failure for unknown booking {}", bookingId);
            return;
        }

        LocalDateTime now = LocalDateTime.now();
        LocalDateTime holdUntil = now.plusMinutes(holdMinutes);
        LocalDateTime retryAt = now.plusMinutes(retryMinutes);

        List<Map<String, Object>> open = jdbc.queryForList(
                "SELECT id, attempts FROM payment_attempts WHERE booking_id = ? AND resolved_at IS NULL "
                + "ORDER BY id DESC LIMIT 1", bookingId);

        if (open.isEmpty()) {
            jdbc.update(
                    "INSERT INTO payment_attempts (booking_id, business_id, user_id, amount, currency, "
                    + "status, failure_code, failure_message, hold_expires_at, next_retry_at) "
                    + "VALUES (?,?,?,?,?, 'FAILED', ?,?,?,?)",
                    bookingId, appt.get("business_id"), appt.get("client_id"),
                    appt.get("price"), currencyFor(appt.get("business_id")),
                    failureCode, trim(failureMessage), holdUntil, retryAt);
        } else {
            long attemptId = ((Number) open.get(0).get("id")).longValue();
            jdbc.update(
                    "UPDATE payment_attempts SET attempts = attempts + 1, status = 'RETRYING', "
                    + "failure_code = ?, failure_message = ?, hold_expires_at = ?, next_retry_at = ? WHERE id = ?",
                    failureCode, trim(failureMessage), holdUntil, retryAt, attemptId);
        }

        // The booking keeps its slot and says why it is not confirmed, rather than being
        // cancelled out from under the customer.
        jdbc.update("UPDATE appointments SET payment_status = 'FAILED', updated_at = NOW() WHERE id = ?", bookingId);
        log.info("Payment failed for booking {} ({}) — slot held until {}", bookingId, failureCode, holdUntil);
    }

    /** The payment came good. Close the attempt and let the booking go on as normal. */
    @Transactional
    public void markRecovered(long bookingId) {
        int rows = jdbc.update(
                "UPDATE payment_attempts SET status = 'RECOVERED', resolved_at = NOW() "
                + "WHERE booking_id = ? AND resolved_at IS NULL", bookingId);
        if (rows > 0) {
            log.info("Booking {} recovered after a failed payment", bookingId);
        }
    }

    /** What the customer sees on a booking that is waiting on a card. */
    public Map<String, Object> status(long bookingId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT status, failure_code, failure_message, attempts, hold_expires_at, created_at "
                + "FROM payment_attempts WHERE booking_id = ? AND resolved_at IS NULL ORDER BY id DESC LIMIT 1",
                bookingId);
        if (rows.isEmpty()) {
            return Map.of("pending", false);
        }
        Map<String, Object> out = new LinkedHashMap<>(rows.get(0));
        out.put("pending", true);
        return out;
    }

    /**
     * Nudge the ones due a nudge, release the ones whose hold has run out.
     *
     * <p>Runs every five minutes rather than on a timer per booking: a scheduler that
     * loses its queue on restart is worse than one that is five minutes late.
     */
    @Scheduled(cron = "${booking.payment-recovery.sweep-cron:0 */5 * * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "paymentRecoverySweep", lockAtMostFor = "PT10M", lockAtLeastFor = "PT1M")
    @Transactional
    public void sweep() {
        if (!sweepEnabled) {
            return;
        }
        remind();
        release();
    }

    private void remind() {
        List<Map<String, Object>> due = jdbc.queryForList(
                "SELECT a.id AS attempt_id, a.booking_id, a.amount, "
                + "ap.client_email, ap.client_name, ap.client_phone, ap.service_name, "
                + "ap.appointment_date, ap.start_time, ap.end_time, "
                + "s.name AS staff_name, b.name AS business_name, u.preferred_locale "
                + "FROM payment_attempts a JOIN appointments ap ON ap.id = a.booking_id "
                + "LEFT JOIN staff s ON s.id = ap.staff_id "
                + "LEFT JOIN businesses b ON b.id = ap.business_id "
                + "LEFT JOIN users u ON u.email = ap.client_email "
                + "WHERE a.resolved_at IS NULL AND a.last_reminder_at IS NULL "
                + "AND a.next_retry_at IS NOT NULL AND a.next_retry_at <= NOW() "
                + "AND (a.hold_expires_at IS NULL OR a.hold_expires_at > NOW()) LIMIT 100");

        for (Map<String, Object> row : due) {
            long bookingId = ((Number) row.get("booking_id")).longValue();
            // One message, not a sequence. A customer whose card was declined does not need
            // telling three times that their card was declined. The reminder is stamped
            // whether or not it sent, so a broken mail server cannot turn this into a loop.
            try {
                notifications.paymentFailed(new BookingNotification(
                        bookingId,
                        (String) row.get("client_email"),
                        (String) row.get("client_name"),
                        (String) row.get("client_phone"),
                        (String) row.get("service_name"),
                        (String) row.get("staff_name"),
                        (String) row.get("business_name"),
                        date(row.get("appointment_date")),
                        time(row.get("start_time")),
                        time(row.get("end_time")),
                        row.get("amount") instanceof BigDecimal d ? d : null,
                        (String) row.get("preferred_locale")));
            } catch (Exception e) {
                log.warn("Could not send a payment-retry reminder for booking {}: {}", bookingId, e.getMessage());
            }
            jdbc.update("UPDATE payment_attempts SET last_reminder_at = NOW() WHERE id = ?", row.get("attempt_id"));
        }
    }

    private void release() {
        List<Map<String, Object>> expired = jdbc.queryForList(
                "SELECT id, booking_id FROM payment_attempts "
                + "WHERE resolved_at IS NULL AND hold_expires_at IS NOT NULL AND hold_expires_at <= NOW() LIMIT 100");

        for (Map<String, Object> row : expired) {
            long bookingId = ((Number) row.get("booking_id")).longValue();
            jdbc.update("UPDATE payment_attempts SET status = 'ABANDONED', resolved_at = NOW() WHERE id = ?",
                    row.get("id"));
            // Only release a booking that is still waiting on this payment. One that was
            // paid another way, or already cancelled, is none of this sweep's business.
            int rows = jdbc.update(
                    "UPDATE appointments SET status = 'CANCELLED', updated_at = NOW() "
                    + "WHERE id = ? AND payment_status = 'FAILED' AND status NOT IN ('CANCELLED','COMPLETED','NO_SHOW')",
                    bookingId);
            if (rows > 0) {
                log.info("Released booking {} — the payment hold expired", bookingId);
            }
        }
    }

    private Map<String, Object> appointment(long bookingId) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, business_id, client_id, price FROM appointments WHERE id = ?", bookingId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String currencyFor(Object businessId) {
        if (businessId == null) {
            return null;
        }
        return jdbc.query("SELECT currency FROM businesses WHERE id = ?",
                rs -> rs.next() ? rs.getString(1) : null, businessId);
    }

    private static java.time.LocalDate date(Object value) {
        return value instanceof java.sql.Date d ? d.toLocalDate()
                : value instanceof java.time.LocalDate d ? d : null;
    }

    private static java.time.LocalTime time(Object value) {
        return value instanceof java.sql.Time t ? t.toLocalTime()
                : value instanceof java.time.LocalTime t ? t : null;
    }

    private static String trim(String message) {
        if (message == null) {
            return null;
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }
}
