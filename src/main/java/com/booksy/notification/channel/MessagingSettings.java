package com.booksy.notification.channel;

import java.util.HashMap;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The messaging keys of platform_settings (set in the admin, secrets write-only), cached for ten
 * seconds. Never throws: unreadable settings mean "off".
 */
@Component
public class MessagingSettings {

    private static final long CACHE_MS = 10_000L;
    private final JdbcTemplate jdbc;
    private volatile Map<String, String> cached = Map.of();
    private volatile long cachedAt;

    public MessagingSettings(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public String get(String key) {
        Map<String, String> m = cached;
        if (System.currentTimeMillis() - cachedAt > CACHE_MS) {
            try {
                Map<String, String> fresh = new HashMap<>();
                jdbc.query("SELECT key, value FROM platform_settings WHERE key LIKE 'sms.%' OR key LIKE 'whatsapp.%' OR key LIKE 'ai.%' OR key LIKE 'notify.%'",
                        rs -> { fresh.put(rs.getString(1), rs.getString(2) == null ? "" : rs.getString(2).trim()); });
                cached = m = fresh;
                cachedAt = System.currentTimeMillis();
            } catch (Exception e) {
                cachedAt = System.currentTimeMillis();
            }
        }
        return m.getOrDefault(key, "");
    }

    public void invalidate() {
        cachedAt = 0;
    }

    /** The admin's platform switch for a channel (notify.sms_enabled / notify.whatsapp_enabled); off unless 'true'. */
    private boolean channelOn(String key) {
        return "true".equalsIgnoreCase(get(key));
    }

    public String smsProvider() {
        if (!channelOn("notify.sms_enabled")) return "off";   // SMS does not exist yet: the admin switch gates every sender
        String p = get("sms.provider").toLowerCase();
        return p.isEmpty() ? "off" : p;
    }

    public String whatsappProvider() {
        if (!channelOn("notify.whatsapp_enabled")) return "off";
        String p = get("whatsapp.provider").toLowerCase();
        return p.isEmpty() ? "off" : p;
    }
}
