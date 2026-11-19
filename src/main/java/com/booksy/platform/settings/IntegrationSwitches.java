package com.booksy.platform.settings;

import java.util.List;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Global on/off for each integration in the marketplace, set by ops in the back office. A key with no
 * row is on; turning one off stops new keys, hooks and feeds of that kind and hides its card.
 */
@Service
public class IntegrationSwitches {

    /** Every integration the marketplace lists, in card order. */
    public static final List<String> KEYS = List.of(
            "google_calendar", "apple_calendar", "webhooks", "api_keys", "data_feeds",
            "tracking", "social_book", "zapier_make");

    private final JdbcTemplate jdbc;

    public IntegrationSwitches(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static String settingKey(String key) {
        return "integration." + key + ".enabled";
    }

    public boolean enabled(String key) {
        List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, settingKey(key));
        return v.isEmpty() || !"false".equalsIgnoreCase(v.get(0));
    }

    public void set(String actor, String key, boolean on) {
        if (!KEYS.contains(key)) throw new IllegalArgumentException("Unknown integration");
        jdbc.update("INSERT INTO platform_settings (key, value, updated_by) VALUES (?, ?, ?) "
                + "ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, updated_by = EXCLUDED.updated_by, updated_at = now()",
                settingKey(key), String.valueOf(on), actor);
        try {
            jdbc.update("INSERT INTO admin_audit (actor_email, action, target_type, target_id, detail) "
                    + "VALUES (?, ?, 'integration', ?, ?)", actor, on ? "integration.on" : "integration.off", key, key);
        } catch (Exception ignored) {
            // an audit write must never fail the switch it records
        }
    }
}
