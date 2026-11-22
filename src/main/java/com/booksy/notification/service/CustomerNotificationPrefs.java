package com.booksy.notification.service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * A customer's own choice, per kind of message and channel. No row means "on"; only an explicit
 * off is stored. Booking confirmation and cancellation are transactional and never listed here.
 */
@Service
@RequiredArgsConstructor
public class CustomerNotificationPrefs {

    public static final List<String> TYPES =
            List.of("BOOKING_REMINDER", "BOOKING_CHANGE", "SALON_NEWS", "LOOKS_STORIES", "MESSAGES", "SUPPORT_REPLY");
    public static final List<String> CHANNELS = List.of("email", "sms", "push");

    private final JdbcTemplate jdbc;

    /** False only when this person switched the kind off on that channel. */
    public boolean allows(String email, String type, String channel) {
        if (email == null || email.isBlank()) return true;
        Integer off = jdbc.queryForObject(
                "SELECT COUNT(*) FROM customer_notification_prefs WHERE email = LOWER(?) AND type = ? "
                        + "AND channel = ? AND enabled = FALSE", Integer.class, email.trim(), type, channel);
        return off == null || off == 0;
    }

    public Map<String, Map<String, Boolean>> get(String email) {
        Map<String, Map<String, Boolean>> out = new LinkedHashMap<>();
        for (String t : TYPES) {
            Map<String, Boolean> c = new LinkedHashMap<>();
            for (String ch : CHANNELS) c.put(ch, true);
            out.put(t, c);
        }
        jdbc.query("SELECT type, channel, enabled FROM customer_notification_prefs WHERE email = LOWER(?)", rs -> {
            Map<String, Boolean> c = out.get(rs.getString(1));
            if (c != null && c.containsKey(rs.getString(2))) c.put(rs.getString(2), rs.getBoolean(3));
        }, email.trim());
        return out;
    }

    /** Merges the given switches; unknown types or channels are ignored. */
    public Map<String, Map<String, Boolean>> put(String email, Map<String, Object> body) {
        for (String t : TYPES) {
            if (!(body.get(t) instanceof Map<?, ?> m)) continue;
            for (String ch : CHANNELS) {
                if (!(m.get(ch) instanceof Boolean on)) continue;
                jdbc.update("INSERT INTO customer_notification_prefs (email, type, channel, enabled) VALUES (LOWER(?),?,?,?) "
                        + "ON CONFLICT (email, type, channel) DO UPDATE SET enabled = EXCLUDED.enabled, updated_at = NOW()",
                        email.trim(), t, ch, on);
            }
        }
        return get(email);
    }
}
