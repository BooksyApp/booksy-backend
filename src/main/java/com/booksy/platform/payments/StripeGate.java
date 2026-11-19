package com.booksy.platform.payments;

import java.util.List;
import java.util.Map;

import com.stripe.Stripe;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

/**
 * Where Stripe's credentials come from, and whether there are any.
 *
 * <p>In the shared kernel so every module can ask without reaching into another module's
 * services: {@code booking.PaymentService} owned this answer while Stripe was only ever
 * used from the booking flow, and Connect and the platform fee are not booking's business.
 *
 * <h2>Two sources, in this order</h2>
 * <ol>
 *   <li>{@code platform_settings} — set from the admin panel (V107).</li>
 *   <li>The environment variables — the fallback.</li>
 * </ol>
 *
 * The panel wins on purpose. The other ordering gives an admin who types a key, saves it,
 * and sees it stored, a system that carries on ignoring it — and the only way to find out
 * why is to read this file. The environment remains the way a deployment arrives already
 * configured.
 *
 * <h2>Why the values are cached</h2>
 * Every charge asks whether Stripe is on. Three settings rows per payment is a query nobody
 * needs, and the answer changes about once a quarter. Ten seconds is long enough to make
 * the reads free and short enough that an admin who saves a key and reloads the page sees
 * it take effect — {@link #invalidate()} makes that immediate for the one caller that
 * knows a write happened.
 */
@Component
@Slf4j
public class StripeGate {

    /** Long enough to make the reads free, short enough that nobody thinks a save was lost. */
    private static final long CACHE_MS = 10_000L;

    private final JdbcTemplate jdbc;
    private final String envSecretKey;
    private final String envPublishableKey;
    private final String envWebhookSecret;
    private final boolean envEnabled;

    private volatile Settings cached;
    private volatile long cachedAt;
    private volatile String appliedApiKey;

    public StripeGate(JdbcTemplate jdbc,
                      @Value("${stripe.secret-key:}") String secretKey,
                      @Value("${stripe.publishable-key:}") String publishableKey,
                      @Value("${STRIPE_WEBHOOK_SECRET:}") String webhookSecret,
                      @Value("${stripe.enabled:false}") boolean enabled) {
        this.jdbc = jdbc;
        this.envSecretKey = blankIfNull(secretKey);
        this.envPublishableKey = blankIfNull(publishableKey);
        this.envWebhookSecret = blankIfNull(webhookSecret);
        this.envEnabled = enabled;
    }

    /** One resolved view of the credentials. */
    public record Settings(boolean enabled, String publishableKey, String secretKey, String webhookSecret,
                           String billingWebhookSecret) {}

    /**
     * The current credentials, panel first.
     *
     * <p>Never throws: a database that cannot be read must leave payments in whatever state
     * the environment describes, not take the application down. Reading settings is not
     * worth a 500 on a booking.
     */
    public Settings settings() {
        Settings snapshot = cached;
        if (snapshot != null && System.currentTimeMillis() - cachedAt < CACHE_MS) return snapshot;

        String secret = envSecretKey;
        String publishable = envPublishableKey;
        String webhook = envWebhookSecret;
        boolean enabled = envEnabled;
        // Panel-only: the billing (subscriptions) endpoint's own signing secret. The server
        // config fallback lives with the subscription module's properties, not here.
        String billingWebhook = "";

        try {
            List<Map<String, Object>> rows = jdbc.queryForList(
                    "SELECT key, value FROM platform_settings WHERE key IN "
                    + "('stripe.enabled','stripe.publishable_key','stripe.secret_key','stripe.webhook_secret',"
                    + "'stripe.billing_webhook_secret')");
            for (Map<String, Object> row : rows) {
                String key = String.valueOf(row.get("key"));
                String value = blankIfNull(row.get("value") == null ? null : String.valueOf(row.get("value")));
                switch (key) {
                    // Only a stored "true" turns it on. A blank row is "the panel has not
                    // been used", which must not override an environment that says yes.
                    case "stripe.enabled" -> { if (!value.isBlank()) enabled = Boolean.parseBoolean(value); }
                    case "stripe.publishable_key" -> { if (!value.isBlank()) publishable = value; }
                    case "stripe.secret_key" -> { if (!value.isBlank()) secret = value; }
                    case "stripe.webhook_secret" -> { if (!value.isBlank()) webhook = value; }
                    case "stripe.billing_webhook_secret" -> { if (!value.isBlank()) billingWebhook = value; }
                    default -> { }
                }
            }
        } catch (Exception e) {
            log.warn("Could not read Stripe settings, falling back to the environment: {}", e.getMessage());
        }

        // An enabled flag with no key is off. The alternative is a deployment that claims
        // payments work and fails on the first charge instead of on this line.
        Settings resolved = new Settings(enabled && !secret.isBlank(), publishable, secret, webhook, billingWebhook);
        cached = resolved;
        cachedAt = System.currentTimeMillis();
        applyToSdk(resolved);
        return resolved;
    }

    /** Drop the cache. Called after the panel writes, so the next read is the new value. */
    public void invalidate() {
        cachedAt = 0L;
    }

    /**
     * Configured <em>and</em> switched on. The key check is not redundant: a deployment that
     * sets the flag and forgets the key is the common mistake, and it must read as "off"
     * rather than fail on the first charge.
     */
    public boolean isStripeEnabled() {
        return settings().enabled();
    }

    /** Public by design — the apps need it to open Stripe's card sheet. */
    public String publishableKey() {
        return settings().publishableKey();
    }

    /** Verifying a webhook signature needs this; nothing else should read it. */
    public String webhookSecret() {
        return settings().webhookSecret();
    }

    /**
     * Signing secret of the billing (subscriptions) webhook endpoint, as saved in the admin
     * panel; blank when none was saved, so the caller can fall back to server config.
     */
    public String billingWebhookSecret() {
        return settings().billingWebhookSecret();
    }

    /**
     * For endpoints that cannot do anything useful without Stripe.
     *
     * <p>503, not 500: nothing is broken, the feature is simply not configured here, and a
     * salon panel should say "payments are not set up" rather than show an error.
     */
    public void requireStripe() {
        if (!isStripeEnabled()) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Payments are not configured");
        }
    }

    /**
     * The Stripe SDK keeps its key in a static field, set once at startup. That is fine
     * while the key can only come from the environment and hopeless the moment it can be
     * changed from a web page — so it is re-applied here whenever the resolved key differs
     * from the one last written, which is the only place that can know.
     */
    private void applyToSdk(Settings resolved) {
        String key = resolved.secretKey();
        if (key.isBlank() || key.equals(appliedApiKey)) return;
        Stripe.apiKey = key;
        appliedApiKey = key;
        log.info("Stripe credentials applied ({})", hint(key));
    }

    /**
     * A key reduced to something safe to log or show: enough to tell two keys apart and
     * to tell test mode from live, and not enough to use.
     */
    public static String hint(String key) {
        if (key == null || key.isBlank()) return "";
        String mode = key.startsWith("sk_live") || key.startsWith("pk_live") ? "live" : "test";
        String tail = key.length() <= 4 ? key : key.substring(key.length() - 4);
        return mode + " ····" + tail;
    }

    private static String blankIfNull(String s) {
        return s == null ? "" : s.trim();
    }
}
