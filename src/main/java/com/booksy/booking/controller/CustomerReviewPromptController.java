package com.booksy.booking.controller;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * customer-app: visits that are finished, paid for, and not yet reviewed.
 *
 * Leaving a review was buried on the booking detail screen, so it only happened if the
 * customer went looking. The moment a review is worth asking for is right after the visit
 * is settled, and the app had no way to know when that was — the booking list carries a
 * status but says nothing about whether a review already exists, so any prompt built on
 * it would have re-asked forever.
 *
 * Eligibility is deliberately both conditions: COMPLETED alone means the salon marked the
 * visit done, and a visit someone walked out of without paying is not one to ask about.
 * A sale linked to the appointment (#38 put appointment_id on sales) is the evidence that
 * money actually changed hands.
 */
@RestController
@RequestMapping("/api/customer/reviews")
@RequiredArgsConstructor
public class CustomerReviewPromptController {

    private final JdbcTemplate jdbc;
    private final com.booksy.booking.api.BookingRefs bookingRefs;

    @GetMapping("/pending")
    public List<Map<String, Object>> pending(Authentication auth) {
        String email = requireEmail(auth);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT a.id, a.public_id, a.business_id, a.staff_id, a.appointment_date, a.start_time, a.price, "
                + "b.name AS business_name, b.cover_image_url, "
                + "COALESCE((SELECT string_agg(vs.name, ' + ' ORDER BY v.start_time, v.id) FROM appointments v "
                + "   JOIN services vs ON vs.id = v.service_id WHERE a.visit_id IS NOT NULL "
                + "   AND v.visit_id = a.visit_id AND v.status <> 'CANCELLED'), s.name) AS service_name, st.name AS staff_name, "
                + "sa.total AS paid_total "
                + "FROM appointments a "
                + "JOIN businesses b ON b.id = a.business_id "
                + "LEFT JOIN services s ON s.id = a.service_id "
                + "LEFT JOIN staff st ON st.id = a.staff_id "
                // The sale is the proof of payment, and its total is what the customer
                // actually paid — which is not always the appointment's list price once a
                // discount or promo code was applied at the till.
                + "JOIN sales sa ON sa.appointment_id = a.id AND sa.status = 'COMPLETED' "
                + "WHERE LOWER(a.client_email) = LOWER(?) AND a.status = 'COMPLETED' "
                + "AND NOT EXISTS (SELECT 1 FROM reviews r JOIN appointments b2 ON b2.id = r.appointment_id "
                + "                WHERE b2.id = a.id OR (a.visit_id IS NOT NULL AND b2.visit_id = a.visit_id)) "
                + "AND NOT EXISTS (SELECT 1 FROM review_prompt_dismissals d JOIN appointments b2 ON b2.id = d.appointment_id "
                + "                WHERE b2.id = a.id OR (a.visit_id IS NOT NULL AND b2.visit_id = a.visit_id)) "
                // One prompt per visit, from its first service, once every service is done.
                + "AND (a.visit_id IS NULL OR (a.id = (SELECT MIN(v.id) FROM appointments v "
                + "      WHERE v.visit_id = a.visit_id AND v.status = 'COMPLETED') "
                + "   AND NOT EXISTS (SELECT 1 FROM appointments v WHERE v.visit_id = a.visit_id "
                + "      AND v.status NOT IN ('COMPLETED', 'CANCELLED')))) "
                // A visit from months ago is not worth interrupting anyone about, and the
                // memory it would be asking about is gone anyway.
                + "AND a.appointment_date >= CURRENT_DATE - INTERVAL '30 days' "
                + "ORDER BY a.appointment_date DESC, a.start_time DESC LIMIT 5",
                email);

        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("appointmentId", r.get("public_id"));
            row.put("businessId", r.get("business_id"));
            row.put("businessName", r.get("business_name"));
            row.put("coverImageUrl", r.get("cover_image_url"));
            row.put("staffId", r.get("staff_id"));
            row.put("staffName", r.get("staff_name"));
            row.put("serviceName", r.get("service_name"));
            row.put("appointmentDate", str(r.get("appointment_date")));
            row.put("startTime", str(r.get("start_time")));
            row.put("paidTotal", r.get("paid_total"));
            out.add(row);
        }
        return out;
    }

    /**
     * "Not now" for one visit. Without this the prompt would return on every launch until
     * the customer gave in and reviewed, which is how a helpful ask turns into nagging.
     * Recorded server-side rather than in the app so dismissing on one device holds on
     * the next, and a rating of 0 keeps it out of the salon's averages.
     */
    @PostMapping("/{appointmentId}/skip")
    public Map<String, Object> skip(Authentication auth, @PathVariable("appointmentId") String appointmentRef) {
        String email = requireEmail(auth);
        long appointmentId = bookingRefs.resolve(appointmentRef);
        Integer mine = jdbc.queryForObject(
                "SELECT COUNT(*) FROM appointments WHERE id = ? AND LOWER(client_email) = LOWER(?)",
                Integer.class, appointmentId, email);
        if (mine == null || mine == 0) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "This booking does not belong to you");
        }
        jdbc.update(
                "INSERT INTO review_prompt_dismissals (appointment_id, client_email) VALUES (?, ?) "
                + "ON CONFLICT (appointment_id) DO NOTHING",
                appointmentId, email);
        return Map.of("appointmentId", appointmentRef.trim(), "dismissed", true);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static String requireEmail(Authentication auth) {
        if (auth == null || auth.getName() == null || auth.getName().isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Authentication required");
        }
        return auth.getName();
    }
}
