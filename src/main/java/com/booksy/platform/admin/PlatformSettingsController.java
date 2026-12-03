package com.booksy.platform.admin;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import com.booksy.platform.payments.StripeGate;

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
     * #106/#107: the app needs this to open Stripe's card sheet.
     *
     * <p>Read through the gate rather than off the configuration, so a key set from the
     * back office reaches the apps without a redeploy — which is the whole point of it
     * being settable there.
     *
     * <p>Only the publishable half is ever exposed here: it identifies the account and can
     * create nothing but tokens against it. The secret key is a different value that this
     * endpoint never reads.
     */
    private final StripeGate stripe;

    @org.springframework.beans.factory.annotation.Value("${app.online-payments.enabled:false}")
    private boolean onlinePaymentsEnabled;

    // Sign-in client ids, comma lists; the first one is handed to the web's buttons.
    @org.springframework.beans.factory.annotation.Value("${app.oauth.google-client-ids:}")
    private String googleClientIds;
    @org.springframework.beans.factory.annotation.Value("${app.oauth.apple-client-ids:}")
    private String appleClientIds;

    private static String first(String csv) {
        if (csv == null) return null;
        for (String s : csv.split(",")) if (!s.isBlank()) return s.trim();
        return null;
    }

    /**
     * @param businessId optional — when a client is looking at one salon, the flags come
     *                   back resolved for it, so a feature rolled out to that salon only
     *                   is actually visible there.
     */
    @GetMapping("/api/public/platform")
    public Map<String, Object> platform(
            @org.springframework.web.bind.annotation.RequestParam(required = false) Long businessId,
            @org.springframework.web.bind.annotation.RequestParam(required = false) String country) {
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
        // Soft "update available" (the minimum above is the hard stop) and where to get it.
        out.put("latestAppVersion", settings.getOrDefault("app.latest_version", "").trim());
        out.put("appStoreUrls", Map.of(
                "ios", settings.getOrDefault("app.ios_url", "").trim(),
                "android", settings.getOrDefault("app.android_url", "").trim(),
                "androidOptin", settings.getOrDefault("app.android_optin_url", "").trim(),
                "customerIos", settings.getOrDefault("app.customer_ios_url", "").trim(),
                "customerAndroid", settings.getOrDefault("app.customer_android_url", "").trim(),
                "customerAndroidOptin", settings.getOrDefault("app.customer_android_optin_url", "").trim()));
        out.put("webMaintenance", "true".equalsIgnoreCase(settings.getOrDefault("web.maintenance", "false")));
        out.put("webMaintenanceMessage", settings.getOrDefault("web.maintenance_message", ""));
        out.put("announcement", settings.getOrDefault("announcement", ""));
        // A-06: where people reach booqi. Empty WhatsApp means "not offered".
        out.put("supportEmail", settings.getOrDefault("support.email", "").trim());
        out.put("supportWhatsapp", settings.getOrDefault("support.whatsapp", "").replaceAll("[^0-9+]", ""));
        // FG-B-01: tracker ids from the admin. Blank = nothing loads on the site; the site
        // additionally waits for the visitor's consent before loading either.
        out.put("metaPixelId", settings.getOrDefault("analytics.meta_pixel_id", "").trim());
        out.put("gaMeasurementId", settings.getOrDefault("analytics.ga_measurement_id", "").trim());
        out.put("customerSignupsOpen",
                !"false".equalsIgnoreCase(settings.getOrDefault("signups.customers_open", "true")));
        out.put("businessSignupsOpen",
                !"false".equalsIgnoreCase(settings.getOrDefault("signups.businesses_open", "true")));
        // booqi-wide customer wallet: every client hides all wallet UI unless this is true.
        out.put("walletEnabled", "true".equalsIgnoreCase(settings.getOrDefault("wallet.enabled", "false").trim()));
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

        // A map should open on the market it is for. With ?country=XX, defaultMap becomes
        // that country's own centre (additive: without it the platform-wide default stays).
        if (country != null && !country.isBlank()) {
            for (Map<String, Object> c : countries) {
                if (country.trim().equalsIgnoreCase(String.valueOf(c.get("code")))
                        && c.get("center_lat") instanceof Number lat && c.get("center_lng") instanceof Number lng) {
                    Object z = c.get("default_zoom");
                    out.put("defaultMap", Map.of("lat", lat.doubleValue(), "lng", lng.doubleValue(),
                            "zoom", z instanceof Number zn ? Math.max(zn.intValue(), 11) : 12));
                }
            }
        }

        // Blank when this deployment has no Stripe configured, which is the app's cue to
        // hide card payments entirely rather than open a card sheet that cannot work.
        Map<String, Object> stripeOut = new LinkedHashMap<>();
        String publishableKey = stripe.publishableKey();
        // Both halves have to be true for the app to get anywhere: the account has to be
        // switched on, and the app needs a key to talk to it with.
        stripeOut.put("enabled", stripe.isStripeEnabled() && !publishableKey.isBlank());
        stripeOut.put("publishableKey", publishableKey);
        out.put("stripe", stripeOut);
        // Checkout redirects need only the secret key, not the publishable one, so the web
        // booking flow keys "Pay online now" off this rather than stripe.enabled.
        // Online payment is off for the first release (founder decision 2026-11-14): it takes
        // both the deploy switch app.online-payments.enabled AND Stripe being configured.
        out.put("onlinePayments", onlinePaymentsEnabled && stripe.isStripeEnabled());

        // Null = that provider is not configured, and the web hides its button.
        Map<String, Object> oauth = new LinkedHashMap<>();
        oauth.put("google", first(googleClientIds));
        oauth.put("apple", first(appleClientIds));
        out.put("oauth", oauth);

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
        // The wallet is opt-in: a client that cannot read this answer must show nothing of it.
        resolved.put("booqi_wallet", "true".equalsIgnoreCase(settings.getOrDefault("wallet.enabled", "false").trim()));
        // Money booqi collects for salons (online card payments, wallet) is owed to them: the payouts page exists while either is on.
        resolved.put("booqi_payouts", (onlinePaymentsEnabled && stripe.isStripeEnabled()) || "true".equalsIgnoreCase(settings.getOrDefault("wallet.enabled", "false").trim()));
        out.put("flags", resolved);

        return out;
    }
}
