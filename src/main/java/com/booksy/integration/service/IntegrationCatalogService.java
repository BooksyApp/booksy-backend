package com.booksy.integration.service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.platform.settings.IntegrationSwitches;

/**
 * The integrations marketplace: what a salon can connect, whether it is connected, and the one
 * integration that stores settings of its own (Meta Pixel / Google Analytics ids for the salon's page).
 * Keys, webhooks and calendar feeds keep their own screens and tables; this only reads their state.
 */
@Service
public class IntegrationCatalogService {

    static final Pattern PIXEL = Pattern.compile("^[0-9]{5,20}$");
    static final Pattern GA = Pattern.compile("^(G|UA|AW)-[A-Z0-9-]{4,20}$");

    private final JdbcTemplate jdbc;
    private final IntegrationSwitches switches;

    public IntegrationCatalogService(JdbcTemplate jdbc, IntegrationSwitches switches) {
        this.jdbc = jdbc;
        this.switches = switches;
    }

    private int count(String sql, Object... args) {
        Integer n = jdbc.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    private Map<String, Object> card(String key, String category, int connected) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key);
        m.put("category", category);
        m.put("enabled", switches.enabled(key));
        m.put("connected", connected > 0);
        m.put("count", connected);
        return m;
    }

    public Map<String, Object> catalog(long businessId) {
        int feeds = count("SELECT COUNT(*) FROM calendar_feed_tokens t JOIN staff s ON s.id = t.staff_id WHERE s.business_id = ?", businessId);
        int hooks = count("SELECT COUNT(*) FROM webhook_endpoints WHERE business_id = ? AND active", businessId);
        int keys = count("SELECT COUNT(*) FROM api_keys WHERE business_id = ? AND revoked_at IS NULL", businessId);
        int dataKeys = count("SELECT COUNT(*) FROM api_keys WHERE business_id = ? AND revoked_at IS NULL "
                + "AND scopes && ARRAY['read:bookings','read:clients','read:services','read:sales']::text[]", businessId);
        Map<String, Object> tracking = trackingOf(businessId);
        int tracked = (tracking.get("metaPixelId") != null ? 1 : 0) + (tracking.get("gaMeasurementId") != null ? 1 : 0);
        int booking = count("SELECT COUNT(*) FROM businesses WHERE id = ? AND COALESCE(online_booking_enabled, true)", businessId);

        List<Map<String, Object>> cards = new ArrayList<>();
        cards.add(card("google_calendar", "calendar", feeds));
        cards.add(card("apple_calendar", "calendar", feeds));
        cards.add(card("webhooks", "developer", hooks));
        cards.add(card("zapier_make", "automation", hooks));
        cards.add(card("api_keys", "developer", keys));
        cards.add(card("data_feeds", "analytics", dataKeys));
        cards.add(card("tracking", "marketing", tracked));
        cards.add(card("social_book", "marketing", booking));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("integrations", cards);
        out.put("tracking", tracking);
        return out;
    }

    /** Ids saved for the salon's own page; null when blank. */
    public Map<String, Object> trackingOf(long businessId) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("metaPixelId", null);
        out.put("gaMeasurementId", null);
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT config->>'metaPixelId' AS pixel, config->>'gaMeasurementId' AS ga FROM business_integrations "
                        + "WHERE business_id = ? AND key = 'tracking' AND enabled", businessId);
        if (!rows.isEmpty()) {
            Object p = rows.get(0).get("pixel");
            Object g = rows.get(0).get("ga");
            if (p != null && !String.valueOf(p).isBlank()) out.put("metaPixelId", String.valueOf(p));
            if (g != null && !String.valueOf(g).isBlank()) out.put("gaMeasurementId", String.valueOf(g));
        }
        return out;
    }

    /** What the public salon page may load: nothing at all while ops has tracking switched off. */
    public Map<String, Object> publicTracking(long businessId) {
        if (!switches.enabled("tracking")) {
            Map<String, Object> none = new LinkedHashMap<>();
            none.put("metaPixelId", null);
            none.put("gaMeasurementId", null);
            return none;
        }
        return trackingOf(businessId);
    }

    public Map<String, Object> saveTracking(long businessId, String pixel, String ga) {
        if (!switches.enabled("tracking")) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Tracking is switched off by booqi for now");
        }
        String p = pixel == null ? "" : pixel.trim();
        String g = ga == null ? "" : ga.trim().toUpperCase(java.util.Locale.ROOT);
        if (!p.isEmpty() && !PIXEL.matcher(p).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Meta Pixel id is digits only");
        }
        if (!g.isEmpty() && !GA.matcher(g).matches()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Google measurement id looks like G-XXXXXXXXXX");
        }
        if (p.isEmpty() && g.isEmpty()) {
            jdbc.update("DELETE FROM business_integrations WHERE business_id = ? AND key = 'tracking'", businessId);
        } else {
            String json = "{\"metaPixelId\":\"" + p + "\",\"gaMeasurementId\":\"" + g + "\"}";
            jdbc.update("INSERT INTO business_integrations (business_id, key, config) VALUES (?, 'tracking', ?::jsonb) "
                    + "ON CONFLICT (business_id, key) DO UPDATE SET config = EXCLUDED.config, enabled = TRUE, updated_at = NOW()",
                    businessId, json);
        }
        return trackingOf(businessId);
    }

    /** The admin's list: every integration with its global switch. */
    public List<Map<String, Object>> adminList() {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String k : IntegrationSwitches.KEYS) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("key", k);
            m.put("enabled", switches.enabled(k));
            out.add(m);
        }
        return out;
    }
}
