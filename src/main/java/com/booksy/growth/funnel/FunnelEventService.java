package com.booksy.growth.funnel;

import java.time.Duration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.platform.security.IpOrigin;

/**
 * Takes one anonymous funnel event from an app or the landing page. Everything that is not exactly
 * right is dropped without a word (the caller always gets 204): an unknown event or app, a bad anonId,
 * an oversized body, a free-text field that does not look like a tag, or more than
 * {@link #PER_MINUTE} events a minute from one IP. The IP is used only as the in-memory rate-limit key
 * and to work out an origin label (GOOGLE / APPLE / OTHER); the IP itself is never written anywhere.
 */
@Service
public class FunnelEventService {

    static final int PER_MINUTE = 20;
    static final int MAX_BODY_BYTES = 1536;

    /** Tags only: no spaces, no '@', so an email or a sentence cannot land in a utm column. */
    private static final Pattern TAG = Pattern.compile("^[a-z0-9][a-z0-9_.\\-]{0,63}$");
    private static final Pattern VERSION = Pattern.compile("^[0-9A-Za-z][0-9A-Za-z._+\\-]{0,31}$");
    /** Short-link code: 6-8 lowercase letters / digits. */
    private static final Pattern LINK_CODE = Pattern.compile("^[a-z0-9]{6,8}$");
    private static final Pattern PLATFORM = Pattern.compile("^[a-z][a-z0-9_]{0,15}$");
    /** A run of 7+ digits is a phone number, not a campaign tag. */
    private static final Pattern PHONE_LIKE = Pattern.compile(".*\\d{7,}.*");

    /**
     * os / browser / deviceType (coarse families), sid (a random per-visit id) and salonId (public id, only
     * read on salon_view) are optional: an old client that sends none of them is accepted exactly as before.
     */
    public record EventIn(String event, String app, String anonId, String appVersion, String platform,
            String source, String utmSource, String utmMedium, String utmCampaign, String linkCode,
            String os, String browser, String deviceType, String sid, String salonId) {
        public EventIn(String event, String app, String anonId, String appVersion, String platform,
                String source, String utmSource, String utmMedium, String utmCampaign, String linkCode) {
            this(event, app, anonId, appVersion, platform, source, utmSource, utmMedium, utmCampaign, linkCode,
                    null, null, null, null, null);
        }

        public EventIn(String event, String app, String anonId, String appVersion, String platform,
                String source, String utmSource, String utmMedium, String utmCampaign) {
            this(event, app, anonId, appVersion, platform, source, utmSource, utmMedium, utmCampaign, null);
        }
    }

    private static final Map<String, String> OS = canon("iOS", "Android", "Windows", "macOS", "other");
    private static final Map<String, String> BROWSER =
            canon("Safari", "Chrome", "Firefox", "Edge", "Opera", "Samsung", "In-app", "other");
    private static final Map<String, String> DEVICE_TYPE = canon("mobile", "desktop", "tablet");

    private static String canonOf(Map<String, String> m, String raw) {
        String k = lower(raw);
        return k == null ? null : m.get(k);
    }

    private static Map<String, String> canon(String... names) {
        Map<String, String> m = new HashMap<>();
        for (String n : names) m.put(n.toLowerCase(Locale.ROOT), n);
        return Map.copyOf(m);
    }

    private final JdbcTemplate jdbc;
    private final Cache<String, AtomicInteger> perIp = Caffeine.newBuilder()
            .maximumSize(100_000)
            .expireAfterWrite(Duration.ofMinutes(1))
            .build();

    public FunnelEventService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** True when the event was stored. */
    public boolean ingest(EventIn in, String ip) {
        return ingest(in, ip, null);
    }

    /** {@code userAgent} is only parsed into coarse families when the client sent none; it is never stored. */
    public boolean ingest(EventIn in, String ip, String userAgent) {
        if (in == null) return false;
        String event = lower(in.event());
        String app = lower(in.app());
        if (app == null || event == null) return false;
        boolean customer = FunnelSteps.CUSTOMER_APPS.contains(app);
        boolean web = FunnelSteps.CUSTOMER_APP.equals(app);
        // The customer site and the customer mobile apps send only customer events; the salon apps and landing only theirs.
        if (customer ? !(web ? FunnelSteps.CUSTOMER_EVENTS : FunnelSteps.CUSTOMER_MOBILE_EVENTS).contains(event)
                : !FunnelSteps.CLIENT_EVENTS.contains(event) || !FunnelSteps.APPS.contains(app)) return false;
        UUID anon = uuid(in.anonId());
        if (anon == null) return false;
        if (!allow(ip)) return false;
        UaFamily.Parsed ua = web ? UaFamily.parse(userAgent) : new UaFamily.Parsed(null, null, null);
        String os = coalesce(canonOf(OS, in.os()), ua.os());
        String browser = coalesce(canonOf(BROWSER, in.browser()), ua.browser());
        String deviceType = coalesce(canonOf(DEVICE_TYPE, in.deviceType()), ua.deviceType());
        UUID sid = customer ? uuid(in.sid()) : null;
        UUID salon = customer && "salon_view".equals(event) ? uuid(in.salonId()) : null;
        jdbc.update("INSERT INTO funnel_events (event, app, platform, app_version, anon_id, source, utm_source, "
                        + "utm_medium, utm_campaign, origin, link_code, os, browser, device_type, session_id, salon_public_id) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                event, app, match(lower(in.platform()), PLATFORM), match(trim(in.appVersion()), VERSION), anon,
                tag(in.source()), tag(in.utmSource()), tag(in.utmMedium()), tag(in.utmCampaign()),
                IpOrigin.label(ip), match(lower(in.linkCode()), LINK_CODE), os, browser, deviceType, sid, salon);
        return true;
    }

    private static String coalesce(String a, String b) {
        return a != null ? a : b;
    }

    boolean allow(String ip) {
        String key = ip == null || ip.isBlank() ? "unknown" : ip;
        return perIp.get(key, k -> new AtomicInteger()).incrementAndGet() <= PER_MINUTE;
    }

    static String tag(String raw) {
        String v = lower(raw);
        if (v == null || PHONE_LIKE.matcher(v).matches()) return null;
        return match(v, TAG);
    }

    private static UUID uuid(String raw) {
        String v = trim(raw);
        if (v == null || v.length() != 36) return null;
        try {
            return UUID.fromString(v);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String match(String v, Pattern p) {
        return v != null && p.matcher(v).matches() ? v : null;
    }

    private static String trim(String v) {
        if (v == null) return null;
        String t = v.trim();
        return t.isEmpty() ? null : t;
    }

    private static String lower(String v) {
        String t = trim(v);
        return t == null ? null : t.toLowerCase(Locale.ROOT);
    }
}
