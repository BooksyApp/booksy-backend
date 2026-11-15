package com.booksy.booking.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * #153: "clients for a business" was implemented twice with divergent SQL and a
 * copy-pasted DTO builder (BookingController + ClientController). This is the single
 * source: one query, one {@link #toDto} mapping.
 *
 * Clients are derived from appointment history (there is no first-class client record
 * for walk-ins); rows are de-duplicated by name/phone/email.
 */
@Service
@RequiredArgsConstructor
public class BusinessClientDirectory {

    private final JdbcTemplate jdbc;

    /**
     * Who a row belongs to. Statistics used to be partitioned by the client's NAME alone, so
     * two different people called "Anna" each showed both their visits, spend, cancellations
     * and no-shows. The account link is the identity when there is one, then the email, then
     * the phone; the name only for a walk-in with nothing else.
     */
    private static final String CLIENT_KEY =
            "COALESCE('c:' || NULLIF(client_id, 0)::text, 'e:' || LOWER(NULLIF(TRIM(client_email), '')), "
            + "'p:' || NULLIF(TRIM(client_phone), ''), 'n:' || LOWER(COALESCE(client_name, '')))";

    private static final String W = " OVER (PARTITION BY " + CLIENT_KEY + ")";

    private static final String LIST_SQL =
            // Every key the salon's bookings carry, computed once (one regexp per booking).
            // The NOT EXISTS below used to OR the three keys inside one correlated scan of
            // all the salon's bookings per client record — clients x bookings regexp calls,
            // 108 ms with 300 clients on staging and growing quadratically (SRE 2026-11-15).
            // Split into three probes of this set, each is a hash anti-join; same rows.
            "WITH booked AS MATERIALIZED (SELECT client_id, LOWER(TRIM(client_email)) AS email, "
            + "regexp_replace(COALESCE(client_phone, ''), '[^0-9]', '', 'g') AS phone "
            + "FROM appointments WHERE business_id = ?) " +
            "SELECT * FROM (" +
            "SELECT * FROM (" +
            "SELECT DISTINCT ON (" + CLIENT_KEY + ") " +
            "COALESCE(client_id, 0) AS client_id, client_name, client_phone, client_email, business_id, " +
            // #36: total_spent/total_visits are revenue metrics — count only money actually
            // collected (COMPLETED), not no-shows or cancelled bookings that never happened.
            "COUNT(*) FILTER (WHERE status = 'COMPLETED')" + W + " AS total_visits, " +
            // What the till actually took for the visit (after a discount), not the list price.
            "SUM(COALESCE((SELECT SUM(s.total - COALESCE(s.tip_amount, 0)) FROM sales s WHERE s.appointment_id = appointments.id), price)) "
            + "FILTER (WHERE status = 'COMPLETED')" + W + " AS total_spent, " +
            // A visit that has happened: a future booking is not the client's last visit.
            "MAX(appointment_date) FILTER (WHERE status NOT IN ('CANCELLED', 'NO_SHOW') "
            + "AND appointment_date <= CURRENT_DATE)" + W + " AS last_visit_date, " +
            "SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END)" + W + " AS pending_appointments, " +
            "SUM(CASE WHEN status = 'CONFIRMED' THEN 1 ELSE 0 END)" + W + " AS confirmed_appointments, " +
            "SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END)" + W + " AS completed_appointments, " +
            "SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END)" + W + " AS cancelled_appointments, " +
            // #36: the one status a salon most needs to see.
            "SUM(CASE WHEN status = 'NO_SHOW' THEN 1 ELSE 0 END)" + W + " AS no_show_appointments " +
            "FROM appointments WHERE business_id = ? AND client_name IS NOT NULL " +
            // Latest row per client wins, so the name and phone shown are the current ones.
            "ORDER BY " + CLIENT_KEY + ", appointment_date DESC" +
            ") per_client " +
            // The business's own client records (added by hand, or imported) that have no
            // booking yet: without them a manually created client never showed up in the list.
            // A record is "booked" when an appointment references its id, or carries the same
            // normalised email / phone. Zero stats, same column shape as the rows above.
            "UNION ALL " +
            "SELECT c.id AS client_id, " +
            "TRIM(c.first_name || ' ' || COALESCE(c.last_name, '')) AS client_name, " +
            "c.phone AS client_phone, c.email AS client_email, c.business_id, " +
            "0::bigint AS total_visits, NULL::numeric AS total_spent, NULL::date AS last_visit_date, " +
            "0::bigint AS pending_appointments, 0::bigint AS confirmed_appointments, " +
            "0::bigint AS completed_appointments, 0::bigint AS cancelled_appointments, " +
            "0::bigint AS no_show_appointments " +
            "FROM clients c WHERE c.business_id = ? AND COALESCE(c.status, 'ACTIVE') <> 'DELETED' " +
            "AND NOT EXISTS (SELECT 1 FROM booked b WHERE b.client_id = c.id) " +
            "AND NOT (NULLIF(TRIM(c.email), '') IS NOT NULL "
            + "AND EXISTS (SELECT 1 FROM booked b WHERE b.email = LOWER(TRIM(c.email)))) " +
            "AND NOT (NULLIF(regexp_replace(COALESCE(c.phone, ''), '[^0-9]', '', 'g'), '') IS NOT NULL "
            + "AND EXISTS (SELECT 1 FROM booked b WHERE b.phone = regexp_replace(c.phone, '[^0-9]', '', 'g'))) " +
            ") u ORDER BY LOWER(COALESCE(client_name, '')), client_email " +
            "LIMIT ? OFFSET ?";   // #157

    /** Every distinct client seen in this business's appointment history, with visit stats. */
    public List<Map<String, Object>> listForBusiness(long businessId, com.booksy.platform.web.PageBounds page) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(LIST_SQL, businessId, businessId, businessId, page.limit(), page.offset())) {
            out.add(toDto(row, businessId));
        }
        return out;
    }

    /** Map one appointment-derived row to the camelCase client shape the dashboards expect. */
    public Map<String, Object> toDto(Map<String, Object> row, long defaultBusinessId) {
        Object rawName = row.get("client_name");
        String fullName = rawName != null ? rawName.toString().trim() : "";
        String[] parts = fullName.split("\\s+", 2);

        Map<String, Object> dto = new LinkedHashMap<>();
        dto.put("id", row.getOrDefault("client_id", 0));
        dto.put("businessId", row.getOrDefault("business_id", defaultBusinessId));
        dto.put("firstName", parts.length > 0 ? parts[0] : fullName);
        dto.put("lastName", parts.length > 1 ? parts[1] : null);
        dto.put("email", row.get("client_email"));
        dto.put("phone", row.get("client_phone"));
        dto.put("birthday", null);
        dto.put("gender", null);
        dto.put("address", null);
        dto.put("city", null);
        dto.put("state", null);
        dto.put("zipCode", null);
        dto.put("country", null);
        dto.put("notes", null);
        dto.put("avatarUrl", null);
        dto.put("preferredLanguage", null);
        dto.put("preferredContactMethod", null);
        dto.put("status", "ACTIVE");
        dto.put("allowMarketingEmails", null);
        dto.put("allowSmsNotifications", null);
        dto.put("createdAt", null);
        dto.put("updatedAt", null);
        dto.put("totalVisits", row.getOrDefault("total_visits", 0));
        dto.put("totalSpent", row.getOrDefault("total_spent", null));
        Object lastVisit = row.get("last_visit_date");
        dto.put("lastVisitDate", lastVisit != null ? lastVisit.toString() : null);
        dto.put("pendingAppointments", row.getOrDefault("pending_appointments", 0));
        dto.put("confirmedAppointments", row.getOrDefault("confirmed_appointments", 0));
        dto.put("completedAppointments", row.getOrDefault("completed_appointments", 0));
        dto.put("cancelledAppointments", row.getOrDefault("cancelled_appointments", 0));
        dto.put("noShowAppointments", row.getOrDefault("no_show_appointments", 0));
        return dto;
    }
}
