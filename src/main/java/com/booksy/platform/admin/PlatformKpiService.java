package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The strip of numbers at the top of each back-office page (read-only).
 *
 * <p>One call per page group, every figure a plain count on the whole platform — the list
 * endpoints return a capped page of rows, so the totals cannot be derived from them. A
 * count that fails comes back as 0 instead of failing the strip: the page has to open
 * even when one query is unhappy.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PlatformKpiService {

    /** A ticket the customer wrote last, still unanswered after this many hours, is "past SLA". */
    static final int SLA_HOURS = 24;

    private final JdbcTemplate jdbc;

    public Map<String, Object> all() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("salons", salons());
        out.put("customers", customers());
        out.put("bookings", bookings());
        out.put("reviews", reviews());
        out.put("support", support());
        out.put("billing", billing());
        return out;
    }

    Map<String, Object> salons() {
        return one("SELECT COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE suspended_at IS NULL) AS active, "
                + "COUNT(*) FILTER (WHERE suspended_at IS NOT NULL) AS suspended, "
                + "COUNT(*) FILTER (WHERE verification_status = 'PENDING') AS pending_verification, "
                + "COUNT(*) FILTER (WHERE created_at >= now() - interval '7 days') AS new_7d "
                + "FROM businesses");
    }

    Map<String, Object> customers() {
        return one("SELECT COUNT(*) AS total, "
                + "COUNT(*) FILTER (WHERE created_at >= now() - interval '7 days') AS new_7d, "
                + "COUNT(*) FILTER (WHERE is_active = false) AS blocked "
                + "FROM users WHERE role = 'CUSTOMER'");
    }

    Map<String, Object> bookings() {
        return one("SELECT "
                + "COUNT(*) FILTER (WHERE appointment_date = CURRENT_DATE) AS today, "
                + "COUNT(*) FILTER (WHERE appointment_date >= CURRENT_DATE - 6 AND appointment_date <= CURRENT_DATE) AS last_7d, "
                + "COUNT(*) FILTER (WHERE appointment_date >= CURRENT_DATE - 6 AND appointment_date <= CURRENT_DATE "
                + "                  AND status = 'CANCELLED') AS cancelled_7d, "
                + "COUNT(*) FILTER (WHERE appointment_date >= CURRENT_DATE - 6 AND appointment_date <= CURRENT_DATE "
                + "                  AND status = 'NO_SHOW') AS no_show_7d "
                + "FROM appointments");
    }

    Map<String, Object> reviews() {
        return one("SELECT COUNT(*) AS total, "
                + "COALESCE(ROUND(AVG(rating) FILTER (WHERE NOT hidden), 2), 0) AS avg_rating, "
                + "COUNT(*) FILTER (WHERE hidden) AS hidden, "
                + "COUNT(*) FILTER (WHERE NOT hidden AND rating <= 2 AND reply IS NULL) AS needs_look, "
                + "COUNT(*) FILTER (WHERE created_at >= now() - interval '7 days') AS new_7d "
                + "FROM reviews");
    }

    Map<String, Object> support() {
        return one("SELECT "
                + "COUNT(*) FILTER (WHERE status IN ('NEW','OPEN','WAITING_ON_USER')) AS open, "
                + "COUNT(*) FILTER (WHERE status IN ('NEW','OPEN') AND last_author_type = 'USER') AS waiting_on_us, "
                + "COUNT(*) FILTER (WHERE status IN ('NEW','OPEN') AND last_author_type = 'USER' "
                + "                  AND last_message_at < now() - interval '" + SLA_HOURS + " hours') AS sla_breached "
                + "FROM support_tickets");
    }

    /**
     * What booqi itself earns, one row per currency (AZN and PLN are never added together):
     * subscription and commission invoices paid in the last 30 days, what is still owed on
     * open or uncollectible invoices, and commission statements not yet invoiced.
     */
    List<Map<String, Object>> billing() {
        try {
            return jdbc.queryForList("SELECT currency, "
                    + "COALESCE(SUM(amount_paid) FILTER (WHERE status = 'PAID' AND paid_at >= now() - interval '30 days'), 0) AS paid_30d, "
                    + "COALESCE(SUM(amount_due - amount_paid) FILTER (WHERE status IN ('OPEN','UNCOLLECTIBLE')), 0) AS outstanding, "
                    + "COALESCE(SUM(amount_paid) FILTER (WHERE status = 'PAID'), 0) AS paid_total "
                    + "FROM billing_invoices GROUP BY currency ORDER BY currency");
        } catch (Exception e) {
            log.warn("Billing KPI query failed: {}", e.toString());
            return List.of();
        }
    }

    private Map<String, Object> one(String sql) {
        try {
            return new LinkedHashMap<>(jdbc.queryForMap(sql));
        } catch (Exception e) {
            log.warn("KPI query failed: {}", e.toString());
            return new LinkedHashMap<>();
        }
    }
}
