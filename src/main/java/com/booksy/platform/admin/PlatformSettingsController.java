package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the apps need to know before they show anything.
 *
 * Public and unauthenticated on purpose: a customer app in maintenance mode has to be
 * able to find that out before it asks anyone to sign in, and a map needs a centre before
 * it knows who is looking at it.
 *
 * Only the keys the clients actually use are exposed. The admin surface reads and writes
 * the whole table; this hands out a fixed shape, so adding an internal setting does not
 * publish it by accident.
 */
@RestController
@RequiredArgsConstructor
public class PlatformSettingsController {

    private final JdbcTemplate jdbc;
    private final FeatureFlagService flags;

    /**
     * #106: the app needs this to talk to Stripe's card sheet, and it differs per
     * environment. Field-injected rather than constructor-injected because this class
     * builds its constructor with Lombok, which does not copy {@code @Value} onto the
     * generated parameter without a lombok.config this project does not have.
     *
     * <p>Safe to publish: a publishable key identifies the account and can create nothing
     * but tokens against it. The secret key is what must never leave the server, and it
     * is a different value that this endpoint never reads.
     */
    @Value("${stripe.publishable-key:}")
    private String stripePublishableKey;

    @Value("${stripe.enabled:false}")
    private boolean stripeEnabled;

    /**
     * @param businessId optional — when a client is looking at one salon, the flags come
     *                   back resolved for it, so a feature rolled out to that salon only
     *                   is actually visible there.
     */
    @GetMapping("/api/public/platform")
    public Map<String, Object> platform(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long businessId) {
        Map<String, String> settings = new LinkedHashMap<>();
        try {
            jdbc.queryForList("SELECT key, value FROM platform_settings")
                    .forEach(row -> settings.put(String.valueOf(row.get("key")),
                            row.get("value") == null ? "" : String.valueOf(row.get("value"))));
        } catch (Exception ignored) {
            // A missing table must not stop the apps starting; the defaults below apply.
        }

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("appMaintenance", "true".equalsIgnoreCase(settings.getOrDefault("app.maintenance", "false")));
        out.put("appMaintenanceMessage", settings.getOrDefault("app.maintenance_message", ""));
        out.put("minAppVersion", settings.getOrDefault("app.min_version", ""));
        out.put("webMaintenance", "true".equalsIgnoreCase(settings.getOrDefault("web.maintenance", "false")));
        out.put("webMaintenanceMessage", settings.getOrDefault("web.maintenance_message", ""));
        out.put("announcement", settings.getOrDefault("announcement", ""));
        out.put("customerSignupsOpen",
                !"false".equalsIgnoreCase(settings.getOrDefault("signups.customers_open", "true")));
        out.put("businessSignupsOpen",
                !"false".equalsIgnoreCase(settings.getOrDefault("signups.businesses_open", "true")));
        out.put("defaultMap", Map.of(
                "lat", Double.parseDouble(settings.getOrDefault("map.default_lat", "50.0614")),
                "lng", Double.parseDouble(settings.getOrDefault("map.default_lng", "19.9366")),
                "zoom", Integer.parseInt(settings.getOrDefault("map.default_zoom", "12"))));

        // Only live countries. A map that offers a country nobody can be booked in is a
        // map that sends customers to an empty screen.
        List<Map<String, Object>> countries;
        try {
            countries = jdbc.queryForList(
                    "SELECT code, name, currency, currency_symbol, dial_code, default_locale, "
                    + "default_timezone, center_lat, center_lng, default_zoom "
                    + "FROM supported_countries WHERE active = true ORDER BY name");
        } catch (Exception e) {
            countries = List.of();
        }
        out.put("countries", countries);

        // Blank when this deployment has no Stripe configured, which is the app's cue to
        // hide card payments entirely rather than open a card sheet that cannot work.
        Map<String, Object> stripe = new LinkedHashMap<>();
        stripe.put("enabled", stripeEnabled && !stripePublishableKey.isBlank());
        stripe.put("publishableKey", stripePublishableKey);
        out.put("stripe", stripe);

        // What is switched on for whoever is asking. Flat key -> boolean, because a client
        // wants `flags.memberships`, not a rule trace.
        Map<String, Object> resolved = new LinkedHashMap<>();
        try {
            flags.resolveFor(businessId).forEach((key, value) -> {
                if (value instanceof Map<?, ?> decision) {
                    resolved.put(key, Boolean.TRUE.equals(decision.get("enabled")));
                }
            });
        } catch (Exception ignored) {
            // No flags table yet: every client falls back to its own defaults.
        }
        out.put("flags", resolved);

        return out;
    }
}
