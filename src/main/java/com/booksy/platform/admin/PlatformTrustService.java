package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The blocklist, verification, and the money owed to people.
 *
 * Three things a marketplace back office has and a database browser does not: a way to
 * stop a banned person coming back, a way to say which salons have been checked, and a
 * view of what the salons owe their own staff — the last of which existed as three tables
 * nobody could see.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformTrustService {

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    // ----- blocklist -----

    public List<Map<String, Object>> blocklist() {
        return jdbc.queryForList(
                "SELECT b.*, c.summary AS case_summary FROM blocklist b "
                + "LEFT JOIN abuse_cases c ON c.id = b.case_id "
                + "ORDER BY b.active DESC, b.created_at DESC LIMIT 500");
    }

    /**
     * Blocking something.
     *
     * A domain block is the blunt one and it is the one that takes out a throwaway-mailbox
     * service in a single row; it is also the one that accidentally bans everyone at a
     * company, so it asks for a reason like the rest and shows up in the list in full.
     */
    @Transactional
    public void block(String actor, String kind, String value, String reason, Long caseId) {
        String type = kind == null ? "" : kind.trim().toLowerCase();
        if (!List.of("email", "phone", "domain").contains(type)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Block an email, a phone or a domain");
        }
        String cleaned = value == null ? "" : value.trim().toLowerCase();
        if (cleaned.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Nothing to block");
        if ("domain".equals(type) && cleaned.contains("@")) {
            cleaned = cleaned.substring(cleaned.indexOf('@') + 1);
        }
        jdbc.update(
                "INSERT INTO blocklist (kind, value, reason, case_id, created_by) VALUES (?, ?, ?, ?, ?) "
                + "ON CONFLICT (kind, value) DO UPDATE SET active = true, reason = EXCLUDED.reason, "
                + "case_id = COALESCE(EXCLUDED.case_id, blocklist.case_id), created_by = EXCLUDED.created_by",
                type, cleaned, reason, caseId, actor);
        admin.audit(actor, "blocklist.add", type, cleaned, reason);
    }

    /** Lifting a block, which is a decision worth recording as much as making one. */
    @Transactional
    public void unblock(String actor, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT kind, value FROM blocklist WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No such entry");
        jdbc.update("UPDATE blocklist SET active = false WHERE id = ?", id);
        admin.audit(actor, "blocklist.remove", String.valueOf(rows.get(0).get("kind")),
                String.valueOf(rows.get(0).get("value")), null);
    }

    /** Undo of {@link #unblock}: the row is only switched back on (it is a soft delete), and the restore is audited. */
    @Transactional
    public void restore(String actor, long id) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT kind, value, active FROM blocklist WHERE id = ?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Blok qeydi tapılmadı");
        if (Boolean.TRUE.equals(rows.get(0).get("active"))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu blok artıq aktivdir");
        }
        jdbc.update("UPDATE blocklist SET active = true WHERE id = ?", id);
        admin.audit(actor, "blocklist.restore", String.valueOf(rows.get(0).get("kind")),
                String.valueOf(rows.get(0).get("value")), null);
    }

    // ----- verification -----

    /**
     * Salons waiting to be checked, and what there is to check them against.
     *
     * There is no document upload yet, so this is deliberately honest about what it can
     * show: the details the salon entered, how long it has been trading, and whether the
     * bookings look like a real business. A badge granted on that basis is worth more than
     * no badge and less than a company registration, and the notes field is where the
     * person says which of the two they did.
     */
    public List<Map<String, Object>> verificationQueue(String status) {
        String state = status == null || status.isBlank() ? "UNVERIFIED" : status.toUpperCase();
        return jdbc.queryForList(
                "SELECT b.id, b.name, b.address, b.phone, b.website, b.country_code, b.created_at, "
                + "b.verification_status, b.verified_at, b.verified_by, b.verification_notes, "
                + "u.email AS owner_email, u.phone AS owner_phone, u.email_verified AS owner_email_verified, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id) AS bookings, "
                + "(SELECT COUNT(*) FROM reviews r WHERE r.business_id = b.id AND NOT r.hidden) AS reviews, "
                + "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id AND s.is_active) AS services "
                + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id "
                + "WHERE b.verification_status = ? AND b.suspended_at IS NULL "
                + "ORDER BY b.created_at LIMIT 200", state);
    }

    @Transactional
    public void setVerification(String actor, long businessId, String status, String notes) {
        String state = status == null ? "" : status.toUpperCase();
        if (!List.of("UNVERIFIED", "PENDING", "VERIFIED", "REJECTED").contains(state)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown verification state");
        }
        if (("VERIFIED".equals(state) || "REJECTED".equals(state)) && (notes == null || notes.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Say what you checked. A badge nobody can justify is worse than no badge.");
        }
        int rows = jdbc.update(
                "UPDATE businesses SET verification_status = ?, verification_notes = ?, "
                + "verified_by = ?, verified_at = CASE WHEN ? = 'VERIFIED' THEN now() ELSE NULL END WHERE id = ?",
                state, notes, actor, state, businessId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Business not found");
        admin.audit(actor, "business.verification", "business", String.valueOf(businessId), state + " — " + notes);
    }

    // ----- what the salons owe their staff -----

    /**
     * Commission earned, paid and outstanding, per salon and per person.
     *
     * Three tables have recorded this since the till was built and nothing has ever shown
     * it. It matters to the platform because unpaid commission is the most common reason a
     * good stylist leaves a salon that books through us.
     */
    public Map<String, Object> payouts(String from, String to) {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("totals", one(
                "SELECT COALESCE(SUM(commission_amount), 0) AS earned, "
                + "COALESCE(SUM(commission_amount) FILTER (WHERE status = 'PAID'), 0) AS paid, "
                + "COALESCE(SUM(commission_amount) FILTER (WHERE status <> 'PAID'), 0) AS outstanding, "
                + "COUNT(*) AS lines FROM commissions "
                + "WHERE (?::date IS NULL OR commission_date >= ?::date) "
                + "AND (?::date IS NULL OR commission_date <= ?::date)", from, from, to, to));

        out.put("byBusiness", rows(
                "SELECT b.id, b.name, b.currency, "
                + "COALESCE(SUM(c.commission_amount), 0) AS earned, "
                + "COALESCE(SUM(c.commission_amount) FILTER (WHERE c.status <> 'PAID'), 0) AS outstanding, "
                + "COUNT(DISTINCT c.staff_id) AS people "
                + "FROM commissions c JOIN businesses b ON b.id = c.business_id "
                + "WHERE (?::date IS NULL OR c.commission_date >= ?::date) "
                + "AND (?::date IS NULL OR c.commission_date <= ?::date) "
                + "GROUP BY b.id, b.name, b.currency HAVING COALESCE(SUM(c.commission_amount), 0) > 0 "
                + "ORDER BY outstanding DESC LIMIT 100", from, from, to, to));

        out.put("owedLongest", rows(
                "SELECT s.id AS staff_id, s.name AS staff_name, b.id AS business_id, b.name AS business_name, "
                + "COALESCE(SUM(c.commission_amount), 0) AS outstanding, MIN(c.commission_date) AS oldest "
                + "FROM commissions c JOIN staff s ON s.id = c.staff_id JOIN businesses b ON b.id = c.business_id "
                + "WHERE c.status <> 'PAID' GROUP BY s.id, s.name, b.id, b.name "
                + "HAVING COALESCE(SUM(c.commission_amount), 0) > 0 ORDER BY MIN(c.commission_date) LIMIT 50"));

        out.put("recentPayments", rows(
                "SELECT p.id, p.amount, p.method, p.status, p.payment_date, p.period_start, p.period_end, "
                + "s.name AS staff_name, b.name AS business_name "
                + "FROM commission_payments p JOIN staff s ON s.id = p.staff_id "
                + "JOIN businesses b ON b.id = p.business_id ORDER BY p.payment_date DESC LIMIT 50"));

        return out;
    }

    // ----- today, across the whole platform -----

    /**
     * What is happening right now.
     *
     * Every other page here is history. This is the one you leave open: today's bookings
     * by hour, what is in a chair at this moment, and where. The platform had no way to
     * tell a quiet Tuesday from an outage.
     */
    public Map<String, Object> live() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("today", one(
                "SELECT COUNT(*) AS bookings, "
                + "COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed, "
                + "COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled, "
                + "COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS no_shows, "
                + "COUNT(DISTINCT business_id) AS salons "
                + "FROM appointments WHERE appointment_date = CURRENT_DATE"));

        out.put("takingsToday", one(
                "SELECT COALESCE(SUM(total), 0) AS gross, COUNT(*) AS sales "
                + "FROM sales WHERE sale_date = CURRENT_DATE AND status = 'COMPLETED'"));

        out.put("bookedToday", count(
                "SELECT COUNT(*) FROM appointments WHERE created_at::date = CURRENT_DATE"));

        out.put("byHour", rows(
                "SELECT EXTRACT(HOUR FROM start_time)::int AS hour, COUNT(*) AS n "
                + "FROM appointments WHERE appointment_date = CURRENT_DATE AND start_time IS NOT NULL "
                + "GROUP BY 1 ORDER BY 1"));

        // In a chair right now, by the salon's own clock. Times are stored local to the
        // salon, so comparing them to one server clock is close enough for a live view
        // and wrong enough that it must not be used for anything that charges money.
        out.put("inProgress", rows(
                "SELECT a.public_id AS id, a.start_time, a.end_time, a.service_name, a.client_name, "
                + "b.name AS business_name, b.timezone "
                + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.appointment_date = CURRENT_DATE AND a.status IN ('CONFIRMED', 'PENDING') "
                + "AND a.start_time <= (now() AT TIME ZONE COALESCE(b.timezone, 'UTC'))::time "
                + "AND a.end_time >= (now() AT TIME ZONE COALESCE(b.timezone, 'UTC'))::time "
                + "ORDER BY a.start_time LIMIT 100"));

        out.put("busiestToday", rows(
                "SELECT b.id, b.name, b.country_code, COUNT(a.id) AS bookings "
                + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.appointment_date = CURRENT_DATE "
                + "GROUP BY b.id, b.name, b.country_code ORDER BY bookings DESC LIMIT 15"));

        out.put("latestBookings", rows(
                "SELECT a.public_id AS id, a.created_at, a.appointment_date, a.start_time, a.service_name, "
                + "a.client_name, a.price, b.name AS business_name, b.country_code "
                + "FROM appointments a LEFT JOIN businesses b ON b.id = a.business_id "
                + "ORDER BY a.created_at DESC LIMIT 25"));

        out.put("signupsToday", one(
                "SELECT COUNT(*) FILTER (WHERE role = 'CUSTOMER') AS customers, "
                + "COUNT(*) FILTER (WHERE role = 'BUSINESS_OWNER') AS owners "
                + "FROM users WHERE created_at::date = CURRENT_DATE"));

        return out;
    }

    // ----- helpers -----

    private Map<String, Object> one(String sql, Object... args) {
        try {
            List<Map<String, Object>> found = jdbc.queryForList(sql, args);
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            log.warn("trust query failed: {}", e.toString());
            return null;
        }
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("trust query failed: {}", e.toString());
            return List.of();
        }
    }

    private long count(String sql, Object... args) {
        try {
            Long n = jdbc.queryForObject(sql, Long.class, args);
            return n == null ? 0 : n;
        } catch (Exception e) {
            return 0;
        }
    }
}
