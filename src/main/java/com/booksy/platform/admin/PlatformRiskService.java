package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The signals worth a person's attention, not accusations.
 *
 * Every query here answers "this looks unusual", never "this is fraud" — the platform has
 * no device fingerprint and no IP log, so the honest ceiling is a shortlist a human works
 * through. Read-only on purpose: nothing here suspends anyone. It hands support the row
 * and the reason, and support decides.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformRiskService {

    private final JdbcTemplate jdbc;

    public Map<String, Object> signals() {
        Map<String, Object> out = new LinkedHashMap<>();

        // Referrals paid to somebody who referred themselves. The same phone number, or
        // the same surname on a brand-new account that never booked, is the cheap version
        // of the check and catches most of it.
        out.put("selfReferrals", rows(
                "SELECT p.id, p.code, p.status, p.reward_points, p.created_at, "
                + "r.id AS referrer_id, r.email AS referrer_email, r.phone AS referrer_phone, "
                + "d.id AS referred_id, d.email AS referred_email, d.phone AS referred_phone, "
                + "(SELECT COUNT(*) FROM appointments a WHERE LOWER(a.client_email) = LOWER(d.email)) AS referred_bookings "
                + "FROM platform_referrals p "
                + "JOIN users r ON r.id = p.referrer_user_id "
                + "JOIN users d ON d.id = p.referred_user_id "
                + "WHERE (r.phone IS NOT NULL AND r.phone = d.phone) "
                + "   OR (r.last_name IS NOT NULL AND r.last_name <> '' AND r.last_name = d.last_name "
                + "       AND NOT EXISTS (SELECT 1 FROM appointments a WHERE LOWER(a.client_email) = LOWER(d.email))) "
                + "ORDER BY p.created_at DESC LIMIT 100"));

        // One person, several accounts. Usually harmless — a work address and a personal
        // one — but it is also how referral bonuses and first-visit discounts get farmed.
        out.put("duplicateAccounts", rows(
                "SELECT phone, COUNT(*) AS accounts, "
                + "string_agg(email, ', ' ORDER BY created_at) AS emails, "
                + "MIN(created_at) AS first_seen, MAX(created_at) AS latest "
                + "FROM users WHERE phone IS NOT NULL AND phone <> '' "
                + "GROUP BY phone HAVING COUNT(*) > 1 ORDER BY COUNT(*) DESC LIMIT 50"));

        // A refund rate well above everyone else's is either a salon in trouble or money
        // going out of the back door. Both want looking at.
        out.put("refundHeavy", rows(
                "SELECT b.id, b.name, b.country_code, "
                + "COALESCE(SUM(s.total), 0) AS takings, "
                + "(SELECT COALESCE(SUM(r.amount), 0) FROM refunds r WHERE r.business_id = b.id "
                + " AND r.created_at >= now() - interval '90 days') AS refunded, "
                + "(SELECT COUNT(*) FROM refunds r WHERE r.business_id = b.id "
                + " AND r.created_at >= now() - interval '90 days') AS refund_count "
                + "FROM businesses b LEFT JOIN sales s ON s.business_id = b.id "
                + "  AND s.status = 'COMPLETED' AND s.sale_date >= CURRENT_DATE - 90 "
                + "GROUP BY b.id, b.name, b.country_code "
                + "HAVING (SELECT COUNT(*) FROM refunds r WHERE r.business_id = b.id "
                + "        AND r.created_at >= now() - interval '90 days') > 0 "
                + "ORDER BY refunded DESC LIMIT 25"));

        // Gift cards issued to the salon's own owner, or issued and drained the same day.
        // A gift card is the easiest instrument on the platform to launder a discount with.
        out.put("giftCardPatterns", rows(
                "SELECT g.code, g.initial_amount, g.balance, g.status, g.created_at, g.updated_at, "
                + "b.id AS business_id, b.name AS business_name, g.issued_to_email, "
                + "CASE WHEN LOWER(g.issued_to_email) = LOWER(u.email) THEN 'issued to the owner' "
                + "     ELSE 'drained the day it was issued' END AS why "
                + "FROM gift_cards g "
                + "JOIN businesses b ON b.id = g.business_id "
                + "LEFT JOIN users u ON u.id = b.owner_id "
                + "WHERE (u.email IS NOT NULL AND LOWER(g.issued_to_email) = LOWER(u.email)) "
                + "   OR (g.balance = 0 AND g.updated_at::date = g.created_at::date AND g.initial_amount >= 100) "
                + "ORDER BY g.created_at DESC LIMIT 50"));

        // Reviews on a salon written by accounts that have never booked it. Either the
        // review is real and the booking was taken off-platform, or it is not real.
        out.put("reviewsWithoutVisits", rows(
                "SELECT r.id, r.rating, r.created_at, b.id AS business_id, b.name AS business_name, "
                + "u.email AS author_email "
                + "FROM reviews r JOIN businesses b ON b.id = r.business_id "
                + "LEFT JOIN users u ON u.id = r.user_id "
                + "WHERE r.appointment_id IS NULL AND u.email IS NOT NULL "
                + "AND NOT EXISTS (SELECT 1 FROM appointments a WHERE a.business_id = r.business_id "
                + "                AND LOWER(a.client_email) = LOWER(u.email)) "
                + "ORDER BY r.created_at DESC LIMIT 50"));

        // Customers who book and cancel constantly. They cost salons their day, and a
        // salon that gets three of them stops trusting the platform.
        out.put("serialCancellers", rows(
                "SELECT LOWER(client_email) AS email, COUNT(*) AS bookings, "
                + "COUNT(*) FILTER (WHERE status = 'CANCELLED') AS cancelled, "
                + "COUNT(*) FILTER (WHERE status = 'NO_SHOW') AS no_shows "
                + "FROM appointments WHERE client_email IS NOT NULL "
                + "AND appointment_date >= CURRENT_DATE - 180 "
                + "GROUP BY LOWER(client_email) "
                + "HAVING COUNT(*) >= 4 AND COUNT(*) FILTER (WHERE status IN ('CANCELLED','NO_SHOW')) * 2 > COUNT(*) "
                + "ORDER BY COUNT(*) FILTER (WHERE status IN ('CANCELLED','NO_SHOW')) DESC LIMIT 50"));

        return withoutSilenced(out);
    }

    /** The column that identifies the subject of each signal's row: what "Bağla" silences. */
    static final Map<String, String> SUBJECT_COLUMN = Map.of(
            "selfReferrals", "id", "duplicateAccounts", "phone", "refundHeavy", "id",
            "giftCardPatterns", "code", "reviewsWithoutVisits", "id", "serialCancellers", "email");

    /** Rows whose subject is silenced (risk_silences, until_at in the future) are left out of every list. */
    private Map<String, Object> withoutSilenced(Map<String, Object> out) {
        java.util.Set<String> silenced = new java.util.HashSet<>();
        try {
            jdbc.query("SELECT signal, subject_key FROM risk_silences WHERE until_at > now()",
                    rs -> { silenced.add(rs.getString("signal") + "|" + rs.getString("subject_key").toLowerCase()); });
        } catch (Exception e) {
            log.warn("risk silences unreadable: {}", e.toString());
            return out;
        }
        if (silenced.isEmpty()) return out;
        for (Map.Entry<String, String> sc : SUBJECT_COLUMN.entrySet()) {
            Object v = out.get(sc.getKey());
            if (!(v instanceof List<?> list)) continue;
            List<Object> kept = new java.util.ArrayList<>();
            for (Object o : list) {
                Object k = o instanceof Map<?, ?> m ? m.get(sc.getValue()) : null;
                if (k == null || !silenced.contains(sc.getKey() + "|" + String.valueOf(k).toLowerCase())) kept.add(o);
            }
            out.put(sc.getKey(), kept);
        }
        return out;
    }

    /** Silences one subject of one signal for {@code days} days (1..365). Returns the until timestamp (ISO). */
    public String silence(String actor, String signal, String subjectKey, String reason, int days) {
        if (!SUBJECT_COLUMN.containsKey(signal)) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "signal tanınmır: " + String.join(", ", SUBJECT_COLUMN.keySet()));
        }
        String key = subjectKey == null ? "" : subjectKey.trim();
        String why = reason == null ? "" : reason.trim();
        if (key.isEmpty() || key.length() > 255) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "subjectKey boşdur və ya çox uzundur");
        }
        if (why.isEmpty()) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "Səbəb yazılmalıdır");
        }
        if (why.length() > 255) why = why.substring(0, 255);
        if (days < 1 || days > 365) {
            throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.BAD_REQUEST, "days 1 ilə 365 arasında olmalıdır");
        }
        java.sql.Timestamp until = jdbc.queryForObject(
                "INSERT INTO risk_silences (signal, subject_key, reason, created_by, until_at) "
                        + "VALUES (?, ?, ?, ?, now() + make_interval(days => ?)) RETURNING until_at",
                java.sql.Timestamp.class, signal, key, why, actor, days);
        return until == null ? null : until.toLocalDateTime().toString();
    }

    private List<Map<String, Object>> rows(String sql, Object... args) {
        try {
            return jdbc.queryForList(sql, args);
        } catch (Exception e) {
            log.warn("risk query failed: {}", e.toString());
            return List.of();
        }
    }
}
