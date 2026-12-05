package com.booksy.booking.controller;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The hub's bell: what happened in the last 30 days that the salon wants to see (new online
 * booking, a customer cancelling, someone joining the waitlist, a new review), built from the
 * data that already exists. The only state is when this team member last marked it read.
 */
@RestController
@RequestMapping("/api/businesses/{businessId}/hub-events")
public class HubEventsController {

    private static final String FEED =
            "SELECT * FROM ("
            + " SELECT 'BOOKING_NEW' AS type, 'b' || id AS ref, created_at AS at, client_name AS who, service_name AS what, "
            + "  appointment_date::text AS d, start_time::text AS t, NULL::int AS rating, id AS apt "
            + "  FROM appointments WHERE business_id = ? AND booking_source IN ('web','api','app_ios','app_android') AND created_at > NOW() - INTERVAL '30 days'"
            + " UNION ALL"
            + " SELECT 'BOOKING_CANCELLED', 'c' || id, cancelled_at, client_name, service_name, appointment_date::text, start_time::text, NULL, id "
            + "  FROM appointments WHERE business_id = ? AND cancelled_by = 'CUSTOMER' AND cancelled_at > NOW() - INTERVAL '30 days'"
            + " UNION ALL"
            + " SELECT 'WAITLIST', 'w' || w.id, w.created_at, w.client_name, s.name, w.preferred_date::text, NULL, NULL, NULL "
            + "  FROM waitlist_entries w LEFT JOIN services s ON s.id = w.service_id "
            + "  WHERE w.business_id = ? AND w.added_by_salon = FALSE AND w.created_at > NOW() - INTERVAL '30 days'"
            + " UNION ALL"
            + " SELECT 'REVIEW', 'r' || id, created_at, NULL, comment, NULL, NULL, rating, NULL "
            + "  FROM reviews WHERE business_id = ? AND created_at > NOW() - INTERVAL '30 days'"
            + ") e WHERE at IS NOT NULL ORDER BY at DESC LIMIT 50";

    private final JdbcTemplate jdbc;

    public HubEventsController(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping
    public Map<String, Object> list(@PathVariable("businessId") long businessId,
                                    @RequestHeader(value = "X-User-Id", required = false) String userId) {
        Timestamp readAt = readAt(businessId, userId);
        List<Map<String, Object>> rows = jdbc.queryForList(FEED, businessId, businessId, businessId, businessId);
        List<Map<String, Object>> events = new ArrayList<>();
        int unread = 0;
        for (Map<String, Object> r : rows) {
            Timestamp at = (Timestamp) r.get("at");
            boolean isNew = readAt == null || at.after(readAt);
            if (isNew) unread++;
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", r.get("ref"));
            e.put("type", r.get("type"));
            e.put("at", at.toLocalDateTime().toString());
            e.put("who", r.get("who"));
            e.put("what", r.get("what"));
            e.put("date", r.get("d"));
            e.put("time", r.get("t"));
            e.put("rating", r.get("rating"));
            e.put("unread", isNew);
            events.add(e);
        }
        return Map.of("unread", unread, "events", events);
    }

    @PostMapping("/read")
    public Map<String, Object> markRead(@PathVariable("businessId") long businessId,
                                        @RequestHeader(value = "X-User-Id", required = false) String userId) {
        Long uid = parse(userId);
        if (uid != null) {
            jdbc.update("INSERT INTO hub_event_reads (business_id, user_id, read_at) VALUES (?, ?, NOW()) "
                    + "ON CONFLICT (business_id, user_id) DO UPDATE SET read_at = NOW()", businessId, uid);
        }
        return Map.of("unread", 0);
    }

    private Timestamp readAt(long businessId, String userId) {
        Long uid = parse(userId);
        if (uid == null) return null;
        return jdbc.query("SELECT read_at FROM hub_event_reads WHERE business_id = ? AND user_id = ?",
                rs -> rs.next() ? rs.getTimestamp(1) : null, businessId, uid);
    }

    private static Long parse(String s) {
        try { return s == null || s.isBlank() ? null : Long.parseLong(s.trim()); } catch (NumberFormatException e) { return null; }
    }
}
