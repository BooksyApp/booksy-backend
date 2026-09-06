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

    private static final String LIST_SQL =
            "SELECT DISTINCT ON (LOWER(COALESCE(client_name, '')), COALESCE(client_phone, ''), COALESCE(client_email, '')) " +
            "COALESCE(client_id, 0) AS client_id, client_name, client_phone, client_email, business_id, " +
            // #36: total_spent/total_visits are revenue metrics — count only money actually
            // collected (COMPLETED), not no-shows or cancelled bookings that never happened.
            // The per-status counters below still count every row in the window.
            "COUNT(*) FILTER (WHERE status = 'COMPLETED') OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS total_visits, " +
            "SUM(price) FILTER (WHERE status = 'COMPLETED') OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS total_spent, " +
            "MAX(appointment_date) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS last_visit_date, " +
            "SUM(CASE WHEN status = 'PENDING' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS pending_appointments, " +
            "SUM(CASE WHEN status = 'CONFIRMED' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS confirmed_appointments, " +
            "SUM(CASE WHEN status = 'COMPLETED' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS completed_appointments, " +
            "SUM(CASE WHEN status = 'CANCELLED' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS cancelled_appointments, " +
            // #36: there was no NO_SHOW counter, so a client who repeatedly failed to turn
            // up read as all-zeros across every status while their no-shows still counted
            // toward nothing visible. The one status a salon most needs to see was the one
            // it could not.
            "SUM(CASE WHEN status = 'NO_SHOW' THEN 1 ELSE 0 END) OVER (PARTITION BY LOWER(COALESCE(client_name, ''))) AS no_show_appointments " +
            "FROM appointments WHERE business_id = ? AND client_name IS NOT NULL " +
            "ORDER BY LOWER(COALESCE(client_name, '')), COALESCE(client_phone, ''), COALESCE(client_email, ''), appointment_date DESC " +
            "LIMIT ? OFFSET ?";   // #157

    /** Every distinct client seen in this business's appointment history, with visit stats. */
    public List<Map<String, Object>> listForBusiness(long businessId, com.booksy.platform.web.PageBounds page) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> row : jdbc.queryForList(LIST_SQL, businessId, page.limit(), page.offset())) {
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
