package com.booksy.notification.service;

import java.text.MessageFormat;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * The operator's wording for booking emails, layered over the bundled messages*.properties.
 * Read through a short cache so a send never waits on the table; an edit evicts it at once on
 * this node and reaches the others within {@link #TTL_MS}. Any failure means "no override",
 * so the email always goes out with the code's text.
 */
@Component
public class MessageOverrides {

    static final long TTL_MS = 30_000;

    private final JdbcTemplate jdbc;
    private volatile Map<String, String> cache = Map.of();
    private volatile long loadedAt = 0;

    public MessageOverrides(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** The operator's text for this key and language (az, en, ru), or null to use the bundled one. */
    public String text(String key, String lang) {
        if (key == null || lang == null) return null;
        long now = System.currentTimeMillis();
        if (now - loadedAt > TTL_MS) reload(now);
        return cache.get(key + "|" + lang);
    }

    public void evict() {
        loadedAt = 0;
    }

    private synchronized void reload(long now) {
        if (now - loadedAt <= TTL_MS) return;
        try {
            Map<String, String> next = new HashMap<>();
            for (Map<String, Object> r : jdbc.queryForList("SELECT msg_key, locale, text FROM message_overrides")) {
                next.put(r.get("msg_key") + "|" + r.get("locale"), String.valueOf(r.get("text")));
            }
            cache = next;
        } catch (Exception ex) {
            // keep the last good copy; never fail a send over wording
        }
        loadedAt = now;
    }

    /** Fills {0}, {1}… like the bundled texts do; an apostrophe in the operator's text stays an apostrophe. */
    public static String format(String text, Locale locale, Object... args) {
        if (args == null || args.length == 0) return text;
        return new MessageFormat(text.replace("'", "''"), locale).format(args);
    }
}
