package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Wow v2 "Hamısı" wall, money and operations aggregates: salons, customers, team members, reviews and the
 * notification log. Counts only (no e-mail, phone, IP or message text). Real (non-test) rows unless includeTest.
 * Cached 60 s per (endpoint, window, includeTest). Percentages are 0..100 with one decimal.
 */
@Service
public class AnalyticsOpsService {

    static final long TTL_MS = 60_000;

    private record Cached(long at, Object value) {}

    private final JdbcTemplate jdbc;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public AnalyticsOpsService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @SuppressWarnings("unchecked")
    private <T> T cached(String key, Supplier<T> load) {
        long now = System.currentTimeMillis();
        Cached c = cache.get(key);
        if (c != null && now - c.at() < TTL_MS) return (T) c.value();
        T v = load.get();
        if (cache.size() > 200) cache.clear();
        cache.put(key, new Cached(now, v));
        return v;
    }

    private static long n(Object o) {
        return o == null ? 0 : ((Number) o).longValue();
    }

    // ----- salons -----

    /**
     * {live, waiting, notBookable, suspended, rejected, total, newInRange, missing:{...}}. Same readiness rules as the
     * Activation page (SalonReadiness: category, services, team, hours, online booking). Suspended wins; then waiting =
     * approval still PENDING; rejected; of the approved rest, live = nothing missing, notBookable = something missing
     * (missing counts those salons by what they lack, one salon can lack several).
     */
    public Map<String, Object> salons(AnalyticsRange r, boolean includeTest) {
        return cached("sal|" + r + "|" + includeTest, () -> {
            String sql = "WITH x AS (SELECT b.created_at, b.suspended_at, b.approval_status, "
                    + "(b.category IS NOT NULL AND btrim(b.category) <> '') AS has_cat, "
                    + "EXISTS (SELECT 1 FROM services s WHERE s.business_id = b.id AND s.is_active) AS has_svc, "
                    + "EXISTS (SELECT 1 FROM staff st WHERE st.business_id = b.id AND st.is_active AND st.visible) AS has_staff, "
                    + "EXISTS (SELECT 1 FROM business_hours h WHERE h.business_id = b.id AND h.is_enabled) AS has_hours, "
                    + "COALESCE(b.online_booking_enabled, FALSE) AS online "
                    + "FROM businesses b WHERE (? OR NOT COALESCE(b.is_test, FALSE))), "
                    + "y AS (SELECT *, (suspended_at IS NULL AND approval_status = 'APPROVED') AS appr, "
                    + "(has_cat AND has_svc AND has_staff AND has_hours AND online) AS ready FROM x) "
                    + "SELECT COUNT(*) AS total, "
                    + "COUNT(*) FILTER (WHERE appr AND ready) AS live, "
                    + "COUNT(*) FILTER (WHERE suspended_at IS NULL AND approval_status = 'PENDING') AS waiting, "
                    + "COUNT(*) FILTER (WHERE appr AND NOT ready) AS not_bookable, "
                    + "COUNT(*) FILTER (WHERE suspended_at IS NOT NULL) AS suspended, "
                    + "COUNT(*) FILTER (WHERE suspended_at IS NULL AND approval_status = 'REJECTED') AS rejected, "
                    + "COUNT(*) FILTER (WHERE created_at >= ? AND created_at < ?) AS new_in_range, "
                    + "COUNT(*) FILTER (WHERE appr AND NOT has_cat) AS m_cat, "
                    + "COUNT(*) FILTER (WHERE appr AND NOT has_svc) AS m_svc, "
                    + "COUNT(*) FILTER (WHERE appr AND NOT has_staff) AS m_staff, "
                    + "COUNT(*) FILTER (WHERE appr AND NOT has_hours) AS m_hours, "
                    + "COUNT(*) FILTER (WHERE appr AND NOT online) AS m_online FROM y";
            Map<String, Object> row = jdbc.queryForMap(sql, includeTest, r.start(), r.end());
            Map<String, Object> missing = new LinkedHashMap<>();
            missing.put("category", n(row.get("m_cat")));
            missing.put("services", n(row.get("m_svc")));
            missing.put("staff", n(row.get("m_staff")));
            missing.put("hours", n(row.get("m_hours")));
            missing.put("onlineBooking", n(row.get("m_online")));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("live", n(row.get("live")));
            out.put("waiting", n(row.get("waiting")));
            out.put("notBookable", n(row.get("not_bookable")));
            out.put("suspended", n(row.get("suspended")));
            out.put("rejected", n(row.get("rejected")));
            out.put("total", n(row.get("total")));
            out.put("newInRange", n(row.get("new_in_range")));
            out.put("missing", missing);
            return out;
        });
    }

    // ----- customers -----

    /**
     * {new, returning, neverBooked, locked, total}. Customer accounts (role CUSTOMER, not deleted). new = signed up in
     * the window; returning = booked in the window (not cancelled) and had a booking before it; neverBooked = no
     * booking under their e-mail at all; locked = sign-in locked right now.
     */
    public Map<String, Object> customers(AnalyticsRange r, boolean includeTest) {
        return cached("cus|" + r + "|" + includeTest, () -> {
            String sql = "WITH a AS (SELECT lower(client_email) AS e, MIN(appointment_date) FILTER (WHERE status <> 'CANCELLED') AS first_d, "
                    + "BOOL_OR(status <> 'CANCELLED' AND appointment_date >= ? AND appointment_date <= ?) AS in_range "
                    + "FROM appointments WHERE client_email IS NOT NULL GROUP BY 1) "
                    + "SELECT COUNT(*) AS total, "
                    + "COUNT(*) FILTER (WHERE u.created_at >= ? AND u.created_at < ?) AS new_c, "
                    + "COUNT(*) FILTER (WHERE a.in_range AND a.first_d < ?) AS returning_c, "
                    + "COUNT(*) FILTER (WHERE a.e IS NULL) AS never_booked, "
                    + "COUNT(*) FILTER (WHERE u.locked_until IS NOT NULL AND u.locked_until > now()) AS locked "
                    + "FROM users u LEFT JOIN a ON a.e = lower(u.email) "
                    + "WHERE u.role = 'CUSTOMER' AND u.deleted_at IS NULL AND (? OR NOT COALESCE(u.is_test, FALSE))";
            Map<String, Object> row = jdbc.queryForMap(sql, java.sql.Date.valueOf(r.from()), java.sql.Date.valueOf(r.to()),
                    r.start(), r.end(), java.sql.Date.valueOf(r.from()), includeTest);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("new", n(row.get("new_c")));
            out.put("returning", n(row.get("returning_c")));
            out.put("neverBooked", n(row.get("never_booked")));
            out.put("locked", n(row.get("locked")));
            out.put("total", n(row.get("total")));
            return out;
        });
    }

    // ----- team members -----

    /**
     * {active, invited, noAccount, inactive, total}, mutually exclusive: inactive = switched off; of the active ones
     * active = has a sign-in account, invited = no account yet but an open (not accepted, revoked or expired) invite,
     * noAccount = no account and no open invite (a name on the calendar only).
     */
    public Map<String, Object> staff(boolean includeTest) {
        return cached("stf|" + includeTest, () -> {
            String sql = "SELECT COUNT(*) AS total, "
                    + "COUNT(*) FILTER (WHERE NOT st.is_active) AS inactive, "
                    + "COUNT(*) FILTER (WHERE st.is_active AND st.user_id IS NOT NULL) AS active, "
                    + "COUNT(*) FILTER (WHERE st.is_active AND st.user_id IS NULL AND EXISTS (SELECT 1 FROM staff_invites i "
                    + "   WHERE i.staff_id = st.id AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at > now())) AS invited, "
                    + "COUNT(*) FILTER (WHERE st.is_active AND st.user_id IS NULL AND NOT EXISTS (SELECT 1 FROM staff_invites i "
                    + "   WHERE i.staff_id = st.id AND i.accepted_at IS NULL AND i.revoked_at IS NULL AND i.expires_at > now())) AS no_account "
                    + "FROM staff st JOIN businesses b ON b.id = st.business_id WHERE (? OR NOT COALESCE(b.is_test, FALSE))";
            Map<String, Object> row = jdbc.queryForMap(sql, includeTest);
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("active", n(row.get("active")));
            out.put("invited", n(row.get("invited")));
            out.put("noAccount", n(row.get("no_account")));
            out.put("inactive", n(row.get("inactive")));
            out.put("total", n(row.get("total")));
            return out;
        });
    }

    // ----- reviews -----

    /**
     * {average, count, dist:{"1".."5"}, unanswered, hidden, scope}. Visible (not hidden) reviews of real salons;
     * scope "all" without a window, "range" with range/from/to (by created_at). average is null without reviews.
     * unanswered = visible, no salon reply.
     */
    public Map<String, Object> reviews(AnalyticsRange r, boolean includeTest) {
        return cached("rev|" + r + "|" + includeTest, () -> {
            boolean all = r == null;
            Timestamp a = all ? Timestamp.valueOf("1970-01-01 00:00:00") : r.start();
            Timestamp b = all ? Timestamp.valueOf("2999-01-01 00:00:00") : r.end();
            Map<String, Object> row = jdbc.queryForMap("SELECT COUNT(*) FILTER (WHERE NOT rv.hidden) AS cnt, "
                    + "COALESCE(SUM(rv.rating) FILTER (WHERE NOT rv.hidden), 0) AS sum_rating, "
                    + "COUNT(*) FILTER (WHERE NOT rv.hidden AND rv.rating = 1) AS d1, "
                    + "COUNT(*) FILTER (WHERE NOT rv.hidden AND rv.rating = 2) AS d2, "
                    + "COUNT(*) FILTER (WHERE NOT rv.hidden AND rv.rating = 3) AS d3, "
                    + "COUNT(*) FILTER (WHERE NOT rv.hidden AND rv.rating = 4) AS d4, "
                    + "COUNT(*) FILTER (WHERE NOT rv.hidden AND rv.rating = 5) AS d5, "
                    + "COUNT(*) FILTER (WHERE NOT rv.hidden AND (rv.reply IS NULL OR btrim(rv.reply) = '')) AS unanswered, "
                    + "COUNT(*) FILTER (WHERE rv.hidden) AS hidden "
                    + "FROM reviews rv JOIN businesses bz ON bz.id = rv.business_id "
                    + "WHERE rv.rating BETWEEN 1 AND 5 AND rv.created_at >= ? AND rv.created_at < ? "
                    + "AND (? OR NOT COALESCE(bz.is_test, FALSE))", a, b, includeTest);
            long count = n(row.get("cnt"));
            Map<String, Object> dist = new LinkedHashMap<>();
            for (int i = 1; i <= 5; i++) dist.put(String.valueOf(i), n(row.get("d" + i)));
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("average", AnalyticsMath.average(n(row.get("sum_rating")), count));
            out.put("count", count);
            out.put("dist", dist);
            out.put("unanswered", n(row.get("unanswered")));
            out.put("hidden", n(row.get("hidden")));
            out.put("scope", all ? "all" : "range");
            return out;
        });
    }

    // ----- notification log -----

    /**
     * [{channel, type, sent, failed, skipped, pending, deliveredRate}] per channel and type from notification_log in
     * the window. deliveredRate = sent / (sent + failed) in percent (null when nothing was attempted). Counts only:
     * no recipient and no message text leave the database.
     */
    public List<Map<String, Object>> notifications(AnalyticsRange r, boolean includeTest) {
        return cached("not|" + r + "|" + includeTest, () -> {
            List<Map<String, Object>> out = new ArrayList<>();
            jdbc.query("SELECT nl.channel, nl.type, COUNT(*) FILTER (WHERE nl.status = 'SENT') AS sent, "
                    + "COUNT(*) FILTER (WHERE nl.status = 'FAILED') AS failed, "
                    + "COUNT(*) FILTER (WHERE nl.status IN ('SKIPPED', 'SUPPRESSED')) AS skipped, "
                    + "COUNT(*) FILTER (WHERE nl.status = 'PENDING') AS pending "
                    + "FROM notification_log nl LEFT JOIN appointments ap ON ap.id = nl.booking_id "
                    + "LEFT JOIN businesses bz ON bz.id = ap.business_id "
                    + "WHERE nl.created_at >= ? AND nl.created_at < ? AND (? OR NOT COALESCE(bz.is_test, FALSE)) "
                    + "GROUP BY nl.channel, nl.type ORDER BY (COUNT(*)) DESC, nl.channel, nl.type LIMIT 200", rs -> {
                        long sent = rs.getLong("sent");
                        long failed = rs.getLong("failed");
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("channel", rs.getString("channel"));
                        m.put("type", rs.getString("type"));
                        m.put("sent", sent);
                        m.put("failed", failed);
                        m.put("skipped", rs.getLong("skipped"));
                        m.put("pending", rs.getLong("pending"));
                        m.put("deliveredRate", sent + failed == 0 ? null : AnalyticsMath.pct(sent, sent + failed));
                        out.add(m);
                    }, r.start(), r.end(), includeTest);
            return out;
        });
    }
}
