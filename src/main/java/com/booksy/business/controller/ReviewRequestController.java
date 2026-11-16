package com.booksy.business.controller;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.platform.ids.api.IdsOut;
import com.booksy.platform.ids.api.PublicIdKind;

/**
 * salon-hub: "Request Reviews".
 *
 * The button has existed since #299 with nothing behind it. A salon with four reviews and
 * four hundred completed visits has no way to close that gap, and the reviews it does have
 * are whoever happened to feel strongly enough to volunteer one.
 *
 * Mounted under /api/businesses/{id}/ and not /api/reviews/: GET /api/reviews/** is
 * permitAll so a salon's reviews can be read without an account, and this endpoint
 * returns customer names, services and dates. Under that prefix it was readable by
 * anyone, and its POST mails a salon's customers.
 *
 * Only visits that are COMPLETED, paid for, and not yet reviewed — asking someone who
 * never paid, or asking twice, is how a useful nudge becomes spam. Consent is honoured:
 * a client who turned marketing email off does not get one. The window is deliberately
 * short; nobody remembers a haircut from three months ago well enough to rate it.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/review-requests")
@RequiredArgsConstructor
@Slf4j
@IdsOut(PublicIdKind.REVIEW)
public class ReviewRequestController {

    private static final int WINDOW_DAYS = 30;

    private final JdbcTemplate jdbc;
    private final BookingNotificationApi notifications;

    /** Who would be asked, so the salon can see the number before sending anything. */
    @GetMapping
    public Map<String, Object> preview(@PathVariable long businessId) {
        List<Map<String, Object>> targets = candidates(businessId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("count", targets.size());
        out.put("windowDays", WINDOW_DAYS);
        out.put("clients", targets.stream()
                .map(r -> Map.of(
                        "clientName", String.valueOf(r.get("client_name")),
                        "serviceName", String.valueOf(r.get("service_name")),
                        "appointmentDate", String.valueOf(r.get("appointment_date"))))
                .toList());
        return out;
    }

    @PostMapping
    public Map<String, Object> send(@PathVariable long businessId) {
        List<Map<String, Object>> targets = candidates(businessId);
        String businessName = businessNameOf(businessId);
        int sent = 0;
        for (Map<String, Object> r : targets) {
            try {
                notifications.reviewRequested(new BookingNotification(
                        ((Number) r.get("id")).longValue(),
                        (String) r.get("client_email"),
                        (String) r.get("client_name"),
                        (String) r.get("client_phone"),
                        (String) r.get("service_name"),
                        (String) r.get("staff_name"),
                        businessName,
                        r.get("appointment_date") == null ? null : ((java.sql.Date) r.get("appointment_date")).toLocalDate(),
                        r.get("start_time") == null ? null : ((java.sql.Time) r.get("start_time")).toLocalTime(),
                        null,
                        null,
                        (String) r.get("preferred_locale")));
                sent++;
                // The request is recorded so a second click does not ask the same person
                // again — the dismissal table already means "do not prompt about this
                // visit", which is exactly what a sent request should also mean.
                jdbc.update("INSERT INTO review_requests (appointment_id, business_id) VALUES (?, ?) "
                        + "ON CONFLICT (appointment_id) DO NOTHING",
                        r.get("id"), businessId);
            } catch (Exception e) {
                log.warn("Review request for appointment {} failed: {}", r.get("id"), e.toString());
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("requested", sent);
        out.put("skipped", targets.size() - sent);
        return out;
    }

    private List<Map<String, Object>> candidates(long businessId) {
        try {
            return jdbc.queryForList(
                    "SELECT a.id, a.client_email, a.client_name, a.client_phone, a.appointment_date, "
                    + "a.start_time, a.preferred_locale, "
                    // A visit is asked about as a whole: "Haircut + Beard trim".
                    + "COALESCE((SELECT string_agg(vs.name, ' + ' ORDER BY v.start_time, v.id) FROM appointments v "
                    + "   JOIN services vs ON vs.id = v.service_id WHERE a.visit_id IS NOT NULL "
                    + "   AND v.visit_id = a.visit_id AND v.status <> 'CANCELLED'), s.name) AS service_name, "
                    + "st.name AS staff_name "
                    + "FROM appointments a "
                    + "LEFT JOIN services s ON s.id = a.service_id "
                    + "LEFT JOIN staff st ON st.id = a.staff_id "
                    + "JOIN sales sa ON sa.appointment_id = a.id AND sa.status = 'COMPLETED' "
                    + "WHERE a.business_id = ? AND a.status = 'COMPLETED' "
                    + "AND a.client_email IS NOT NULL "
                    + "AND a.appointment_date >= CURRENT_DATE - ? "
                    + "AND NOT EXISTS (SELECT 1 FROM reviews r JOIN appointments b ON b.id = r.appointment_id "
                    + "                WHERE b.id = a.id OR (a.visit_id IS NOT NULL AND b.visit_id = a.visit_id)) "
                    + "AND NOT EXISTS (SELECT 1 FROM review_requests q JOIN appointments b ON b.id = q.appointment_id "
                    + "                WHERE b.id = a.id OR (a.visit_id IS NOT NULL AND b.visit_id = a.visit_id)) "
                    // One request per visit: asked once, from its first service, and only
                    // when every service that is still on has been done.
                    + "AND (a.visit_id IS NULL OR (a.id = (SELECT MIN(v.id) FROM appointments v "
                    + "      WHERE v.visit_id = a.visit_id AND v.status = 'COMPLETED') "
                    + "   AND NOT EXISTS (SELECT 1 FROM appointments v WHERE v.visit_id = a.visit_id "
                    + "      AND v.status NOT IN ('COMPLETED', 'CANCELLED')))) "
                    // Consent: a client who turned marketing email off is not asked.
                    + "AND NOT EXISTS (SELECT 1 FROM clients c WHERE c.business_id = a.business_id "
                    + "                AND LOWER(c.email) = LOWER(a.client_email) "
                    + "                AND c.allow_marketing_emails IS FALSE) "
                    + "ORDER BY a.appointment_date DESC",
                    businessId, WINDOW_DAYS);
        } catch (Exception e) {
            log.warn("Review request candidates failed for business {}: {}", businessId, e.toString());
            return List.of();
        }
    }

    private String businessNameOf(long businessId) {
        List<String> names = jdbc.queryForList(
                "SELECT name FROM businesses WHERE id = ?", String.class, businessId);
        return names.isEmpty() ? null : names.get(0);
    }
}
