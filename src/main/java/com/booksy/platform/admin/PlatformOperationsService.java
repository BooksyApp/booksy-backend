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
 * The part of the back office that is about running a marketplace, not a database.
 *
 * The other services answer "what is this row" and "change this row". These are the
 * questions a platform of this size has to be able to ask about itself: which salons
 * signed up and never became bookable, whether customers come back, what needs moderating,
 * whether the integrations are actually delivering, and who is signed in right now.
 *
 * Everything here is a read except moderation, sessions and notes, which are audited.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformOperationsService {

    // Setter-injected so hand-built instances in tests need not supply it.
    private com.booksy.platform.security.UserSessionState sessionState;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSessionState(com.booksy.platform.security.UserSessionState sessionState) {
        this.sessionState = sessionState;
    }

    private final JdbcTemplate jdbc;
    private final PlatformAdminService admin;

    // ----- activation: the salons that signed up and never started -----

    /**
     * A salon is not "live" because it registered — it is live when a customer can book it.
     *
     * Four things have to be true, and a salon missing any one of them is invisible in the
     * apps while looking perfectly healthy in the businesses list. This is the single most
     * valuable list in the back office: every row is revenue that signed up and stalled.
     */
    public Map<String, Object> activation() {
        Map<String, Object> out = new LinkedHashMap<>();

        List<Map<String, Object>> stalled = rows(
                "SELECT b.id, b.name, b.country_code, b.created_at, b.online_booking_enabled, b.category, "
                + "(SELECT COUNT(*) FROM services s WHERE s.business_id = b.id AND s.is_active) AS services, "
                + "(SELECT COUNT(*) FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible) AS staff, "
                + "(SELECT COUNT(*) FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled) AS hours, "
                + "(SELECT COUNT(*) FROM appointments a WHERE a.business_id = b.id) AS bookings, "
                + "u.email AS owner_email, u.phone AS owner_phone "
                + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id "
                + "WHERE b.suspended_at IS NULL "
                + "ORDER BY b.created_at DESC LIMIT 500");

        List<Map<String, Object>> blocked = new java.util.ArrayList<>();
        for (Map<String, Object> row : stalled) {
            // Same rule set as the salon-hub banner (SalonReadiness), labelled for ops.
            List<String> missing = new java.util.ArrayList<>();
            for (String key : com.booksy.platform.readiness.SalonReadiness.missingRequired(
                    num(row.get("services")), num(row.get("staff")), num(row.get("hours")),
                    Boolean.TRUE.equals(row.get("online_booking_enabled")), (String) row.get("category"))) {
                missing.add(switch (key) {
                    case "category" -> "no category";
                    case "services" -> "no services";
                    case "staff" -> "no team";
                    case "hours" -> "no opening hours";
                    default -> "online booking off";
                });
            }
            if (missing.isEmpty()) continue;
            Map<String, Object> entry = new LinkedHashMap<>(row);
            entry.put("missing", missing);
            blocked.add(entry);
        }
        out.put("blocked", blocked);

        out.put("funnel", one(
                "SELECT COUNT(*) AS registered, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM services s WHERE s.business_id = b.id AND s.is_active)) AS with_services, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled)) AS with_hours, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM appointments a WHERE a.business_id = b.id)) AS with_a_booking, "
                + "COUNT(*) FILTER (WHERE EXISTS (SELECT 1 FROM appointments a WHERE a.business_id = b.id "
                + "  AND a.appointment_date >= CURRENT_DATE - 30)) AS active_30d "
                + "FROM businesses b WHERE b.suspended_at IS NULL"));

        // A salon that was working and stopped is a different problem from one that never
        // started, and it is the more urgent of the two.
        out.put("goneQuiet", rows(
                "SELECT b.id, b.name, b.country_code, u.email AS owner_email, "
                + "MAX(a.appointment_date) AS last_booking, COUNT(a.id) AS bookings_all_time "
                + "FROM businesses b LEFT JOIN users u ON u.id = b.owner_id "
                + "JOIN appointments a ON a.business_id = b.id "
                + "WHERE b.suspended_at IS NULL "
                + "GROUP BY b.id, b.name, b.country_code, u.email "
                + "HAVING MAX(a.appointment_date) < CURRENT_DATE - 30 "
                + "ORDER BY MAX(a.appointment_date) DESC LIMIT 100"));

        out.put("ttfb", timeToFirstBooking());
        return out;
    }

    /**
     * Time to first booking: days from the salon's registration to its first customer booking. Derived from
     * MIN(appointments.created_at) (the same rule as the funnel step first_booking_received), so there is no
     * stored first_booking_at that could drift. {medianDays, rows:[{businessId, name, firstBookingAt, days}]},
     * newest first, at most 50 rows; the median covers every salon, not only the listed rows.
     */
    private Map<String, Object> timeToFirstBooking() {
        List<Map<String, Object>> all = rows(
                "SELECT b.id AS \"businessId\", b.name AS name, MIN(a.created_at) AS \"firstBookingAt\", "
                + "ROUND(EXTRACT(EPOCH FROM (MIN(a.created_at) - b.created_at)) / 86400.0, 1) AS days "
                + "FROM businesses b JOIN appointments a ON a.business_id = b.id "
                + "WHERE NOT COALESCE(b.is_test, FALSE) AND b.suspended_at IS NULL "
                + "AND a.booking_source IN ('web', 'web_marketplace', 'web_link', 'qr', 'widget', 'app_ios', 'app_android') "
                + "GROUP BY b.id, b.name, b.created_at ORDER BY MIN(a.created_at) DESC");
        double[] days = all.stream().filter(r -> r.get("days") instanceof Number)
                .mapToDouble(r -> Math.max(0, ((Number) r.get("days")).doubleValue())).sorted().toArray();
        Double median = days.length == 0 ? null
                : days.length % 2 == 1 ? days[days.length / 2] : (days[days.length / 2 - 1] + days[days.length / 2]) / 2.0;
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("medianDays", median == null ? null : Math.round(median * 10) / 10.0);
        t.put("rows", all.size() > 50 ? new java.util.ArrayList<>(all.subList(0, 50)) : all);
        return t;
    }

    // ----- retention: do people come back -----

    /**
     * Cohorts, repeat rate and churn — the numbers that say whether this is a marketplace
     * or a directory.
     *
     * Finance shows what was processed, which grows simply by adding salons. This shows
     * whether the customers already here are coming back, which is the only version of
     * growth that compounds.
     */
    public Map<String, Object> retention() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("customerCohorts", rows(
                "WITH first_visit AS ("
                + "  SELECT LOWER(client_email) AS email, MIN(appointment_date) AS started "
                + "  FROM appointments WHERE client_email IS NOT NULL AND status <> 'CANCELLED' "
                + "  GROUP BY LOWER(client_email)"
                + "), visits AS ("
                + "  SELECT LOWER(client_email) AS email, COUNT(*) AS n "
                + "  FROM appointments WHERE client_email IS NOT NULL AND status <> 'CANCELLED' "
                + "  GROUP BY LOWER(client_email)"
                + ") "
                + "SELECT to_char(date_trunc('month', f.started), 'YYYY-MM') AS month, "
                + "COUNT(*) AS customers, "
                + "COUNT(*) FILTER (WHERE v.n >= 2) AS returned, "
                + "COUNT(*) FILTER (WHERE v.n >= 4) AS regulars, "
                + "ROUND(AVG(v.n)::numeric, 2) AS average_visits "
                + "FROM first_visit f JOIN visits v ON v.email = f.email "
                + "WHERE f.started >= CURRENT_DATE - 365 "
                + "GROUP BY 1 ORDER BY 1"));

        out.put("newVsReturning", rows(
                "WITH first_visit AS ("
                + "  SELECT LOWER(client_email) AS email, MIN(appointment_date) AS started "
                + "  FROM appointments WHERE client_email IS NOT NULL AND status <> 'CANCELLED' "
                + "  GROUP BY LOWER(client_email)"
                + ") "
                + "SELECT to_char(date_trunc('month', a.appointment_date), 'YYYY-MM') AS month, "
                + "COUNT(*) FILTER (WHERE date_trunc('month', a.appointment_date) = date_trunc('month', f.started)) AS first_time, "
                + "COUNT(*) FILTER (WHERE date_trunc('month', a.appointment_date) > date_trunc('month', f.started)) AS returning "
                + "FROM appointments a JOIN first_visit f ON f.email = LOWER(a.client_email) "
                + "WHERE a.appointment_date >= CURRENT_DATE - 365 AND a.status <> 'CANCELLED' "
                + "GROUP BY 1 ORDER BY 1"));

        out.put("headline", one(
                "WITH visits AS ("
                + "  SELECT LOWER(client_email) AS email, COUNT(*) AS n "
                + "  FROM appointments WHERE client_email IS NOT NULL AND status <> 'CANCELLED' "
                + "  GROUP BY LOWER(client_email)"
                + ") "
                + "SELECT COUNT(*) AS customers, "
                + "COUNT(*) FILTER (WHERE n >= 2) AS repeat_customers, "
                + "ROUND(AVG(n)::numeric, 2) AS visits_per_customer FROM visits"));

        // Cancellation and no-show rates are the health of the supply side: a salon that
        // no-shows a fifth of its bookings is a salon customers stop trusting the app for.
        out.put("qualityByBusiness", rows(
                "SELECT b.id, b.name, COUNT(a.id) AS bookings, "
                + "COUNT(*) FILTER (WHERE a.status = 'CANCELLED') AS cancelled, "
                + "COUNT(*) FILTER (WHERE a.status = 'NO_SHOW') AS no_shows, "
                + "ROUND(100.0 * COUNT(*) FILTER (WHERE a.status IN ('CANCELLED','NO_SHOW')) / COUNT(a.id), 1) AS bad_rate "
                + "FROM appointments a JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.appointment_date >= CURRENT_DATE - 90 "
                + "GROUP BY b.id, b.name HAVING COUNT(a.id) >= 10 "
                + "ORDER BY bad_rate DESC LIMIT 25"));

        return out;
    }

    // ----- moderation -----

    /**
     * What a person has to look at, rather than every review ever written.
     *
     * A queue, not a list: one- and two-star reviews the salon has not answered, anything
     * carrying what looks like a phone number or an email address, and whatever has
     * already been hidden so a decision can be reversed.
     */
    public Map<String, Object> moderation() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("needsLook", rows(
                "SELECT r.id, r.rating, r.comment, r.created_at, r.reply, b.id AS business_id, b.name AS business_name, "
                + "COALESCE(u.first_name || ' ' || u.last_name, 'Customer') AS author, u.email AS author_email "
                + "FROM reviews r LEFT JOIN businesses b ON b.id = r.business_id "
                + "LEFT JOIN users u ON u.id = r.user_id "
                + "WHERE r.hidden = false AND r.rating <= 2 AND r.reply IS NULL "
                + "ORDER BY r.created_at DESC LIMIT 100"));

        // Contact details in a public review are how a salon gets taken off-platform, and
        // how a customer gets doxxed. Crude on purpose: a person decides, this only finds.
        out.put("contactDetails", rows(
                "SELECT r.id, r.rating, r.comment, r.created_at, b.name AS business_name "
                + "FROM reviews r LEFT JOIN businesses b ON b.id = r.business_id "
                + "WHERE r.hidden = false AND ("
                + "  r.comment ~ '[0-9][0-9 .-]{7,}' OR r.comment ILIKE '%@%.%' "
                + "  OR r.comment ILIKE '%http%' OR r.comment ILIKE '%whatsapp%') "
                + "ORDER BY r.created_at DESC LIMIT 100"));

        out.put("hidden", rows(
                "SELECT r.id, r.rating, r.comment, r.hidden_reason, r.hidden_at, b.name AS business_name "
                + "FROM reviews r LEFT JOIN businesses b ON b.id = r.business_id "
                + "WHERE r.hidden = true ORDER BY r.hidden_at DESC LIMIT 100"));

        out.put("counts", one(
                "SELECT COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE hidden) AS hidden, "
                + "COUNT(*) FILTER (WHERE rating <= 2 AND NOT hidden) AS low, "
                + "COUNT(*) FILTER (WHERE created_at >= now() - interval '7 days') AS last7 "
                + "FROM reviews"));

        return out;
    }

    /**
     * Off the salon's page, still in the database.
     *
     * Deleting was the only tool, and it destroyed the evidence for the complaint that
     * usually follows. Hiding is reversible and keeps the row; deletion stays available
     * for the cases that genuinely have to be erased.
     */
    @Transactional
    public void setReviewHidden(String actor, long reviewId, boolean hidden, String reason) {
        if (hidden && (reason == null || reason.isBlank())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Say why it is being hidden");
        }
        int rows = jdbc.update(
                "UPDATE reviews SET hidden = ?, hidden_reason = ?, hidden_at = ? WHERE id = ?",
                hidden, hidden ? reason : null, hidden ? new java.sql.Timestamp(System.currentTimeMillis()) : null,
                reviewId);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Review not found");
        admin.audit(actor, hidden ? "review.hide" : "review.unhide", "review", String.valueOf(reviewId), reason);
    }

    // ----- integrations -----

    /**
     * Whether the things that talk to the outside world are actually working.
     *
     * Stripe webhooks, mail, and push. When money does not arrive or a reminder does not
     * send, this is the page that says which of the three broke, instead of three people
     * guessing.
     */
    public Map<String, Object> integrations() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("stripe", one(
                "SELECT COUNT(*) AS events, MAX(processed_at) AS last_event, "
                + "COUNT(*) FILTER (WHERE processed_at >= now() - interval '24 hours') AS last24h "
                + "FROM stripe_events"));
        out.put("stripeRecent", rows(
                "SELECT event_id, event_type, processed_at FROM stripe_events "
                + "ORDER BY processed_at DESC LIMIT 25"));
        out.put("stripeByType", rows(
                "SELECT event_type, COUNT(*) AS n FROM stripe_events "
                + "WHERE processed_at >= now() - interval '30 days' GROUP BY event_type ORDER BY n DESC LIMIT 20"));

        out.put("mailByType", rows(
                "SELECT type, COUNT(*) AS sent, COUNT(*) FILTER (WHERE status NOT IN ('SENT', 'SUPPRESSED')) AS failed "
                + "FROM notification_log WHERE created_at >= now() - interval '30 days' AND routed_to IS NULL "
                + "GROUP BY type ORDER BY sent DESC"));

        out.put("push", one(
                "SELECT COUNT(*) AS devices, COUNT(DISTINCT owner_email) AS accounts, MAX(created_at) AS newest "
                + "FROM device_tokens WHERE active"));

        // Payment intents that were started and never confirmed: money the customer thinks
        // they have paid and the salon has not received.
        out.put("danglingPayments", rows(
                "SELECT a.public_id AS id, a.appointment_date, a.payment_status, a.stripe_payment_intent, b.name AS business_name "
                + "FROM appointments a LEFT JOIN businesses b ON b.id = a.business_id "
                + "WHERE a.stripe_payment_intent IS NOT NULL AND a.payment_status <> 'PAID' "
                + "AND a.appointment_date >= CURRENT_DATE - 30 "
                + "ORDER BY a.appointment_date DESC LIMIT 50"));

        return out;
    }

    // ----- sessions and account security -----

    /** Who is signed in, what is locked, and what has been revoked. */
    public Map<String, Object> security() {
        Map<String, Object> out = new LinkedHashMap<>();

        out.put("sessions", one(
                "SELECT COUNT(*) AS active, COUNT(DISTINCT user_id) AS accounts "
                + "FROM refresh_tokens WHERE expires_at > now()"));

        out.put("lockedOut", rows(
                "SELECT id, email, first_name, last_name, role, failed_login_count, locked_until "
                + "FROM users WHERE locked_until > now() OR failed_login_count >= 3 "
                + "ORDER BY failed_login_count DESC LIMIT 50"));

        out.put("busiestSessions", rows(
                "SELECT u.id, u.email, u.role, COUNT(t.id) AS sessions, MAX(t.created_at) AS newest "
                + "FROM refresh_tokens t JOIN users u ON u.id = t.user_id "
                + "WHERE t.expires_at > now() GROUP BY u.id, u.email, u.role "
                + "ORDER BY sessions DESC LIMIT 25"));

        out.put("revoked24h", count(
                "SELECT COUNT(*) FROM revoked_access_tokens WHERE revoked_at >= now() - interval '24 hours'"));

        out.put("admins", rows(
                "SELECT id, email, first_name, last_name, created_at FROM users WHERE role = 'ADMIN' ORDER BY id"));

        return out;
    }

    /** Sign someone out of everything — a shared laptop, a lost phone, a leaver. */
    @Transactional
    public void endSessions(String actor, long userId) {
        int rows = jdbc.update("DELETE FROM refresh_tokens WHERE user_id = ?", userId);
        // The access tokens already out there die too, not in 24 hours.
        if (sessionState != null) sessionState.revokeAll(userId);
        admin.audit(actor, "user.sessions_ended", "user", String.valueOf(userId), rows + " sessions");
    }

    // ----- support notes -----

    /**
     * What support already knows about this record.
     *
     * The audit trail says what changed; it never says why, and it has nothing at all
     * about the calls that changed nothing. Without this, every conversation about the
     * same salon starts from zero.
     */
    public List<Map<String, Object>> notes(String targetType, String targetId) {
        return rows(
                "SELECT id, author_email, body, pinned, created_at FROM admin_notes "
                + "WHERE target_type = ? AND target_id = ? ORDER BY pinned DESC, created_at DESC LIMIT 200",
                targetType, targetId);
    }

    @Transactional
    public void addNote(String actor, String targetType, String targetId, String body, boolean pinned) {
        if (body == null || body.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "An empty note helps nobody");
        }
        jdbc.update(
                "INSERT INTO admin_notes (target_type, target_id, author_email, body, pinned) VALUES (?, ?, ?, ?, ?)",
                targetType, targetId, actor, body.trim(), pinned);
    }

    @Transactional
    public void deleteNote(String actor, long id) {
        jdbc.update("DELETE FROM admin_notes WHERE id = ?", id);
        admin.audit(actor, "note.delete", "note", String.valueOf(id), null);
    }

    // ----- helpers -----

    private Map<String, Object> one(String sql, Object... args) {
        try {
            List<Map<String, Object>> found = jdbc.queryForList(sql, args);
            return found.isEmpty() ? null : found.get(0);
        } catch (Exception e) {
            log.warn("ops query failed: {}", e.toString());
            return null;
        }
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("ops query failed: {}", e.toString());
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

    private static long num(Object value) {
        return value instanceof Number n ? n.longValue() : 0;
    }
}
