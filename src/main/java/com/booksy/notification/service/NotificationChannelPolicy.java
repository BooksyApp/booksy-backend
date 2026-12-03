package com.booksy.notification.service;

import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The one place that decides which channel a notification goes out on.
 *
 * Founder policy (2026-12-04): SMS and WhatsApp do not exist yet; the default channel is email; a
 * recipient who has the mobile app (an active IOS/ANDROID device token) gets push instead, with email
 * as the fallback; only the platform admin controls channels. The allowed set is the platform set
 * (EMAIL, PUSH, plus SMS/WHATSAPP only when the admin flips notify.sms_enabled / notify.whatsapp_enabled)
 * intersected with the admin's per-salon override. Nothing a salon saves can widen it.
 */
@Service
@Slf4j
public class NotificationChannelPolicy {

    public enum Channel { EMAIL, PUSH, SMS, WHATSAPP }

    /** Whose device tokens count: customers use the customer app, salon people the business app. */
    public enum Audience { CUSTOMER, BUSINESS }

    /** Transactional kinds that are email whatever else is true: security, legal, onboarding. */
    private static final Set<String> ALWAYS_EMAIL = Set.of(
            "PASSWORD_RESET", "OTP", "VERIFICATION", "EMAIL_VERIFICATION", "VERIFICATION_CODE", "LOGIN_CODE",
            "STAFF_INVITE", "INVITATION", "ASSISTED_SALON_INVITE", "ASSISTED_SALON", "ANDROID_TESTER",
            "ACCOUNT_SECURITY", "SECURITY", "LEGAL", "TERMS", "ACCOUNT_DELETION", "SUPPORT_REPLY");

    private static final long CACHE_MS = 10_000L;

    private final JdbcTemplate jdbc;
    private volatile boolean smsOn;
    private volatile boolean whatsappOn;
    private volatile long cachedAt;

    public NotificationChannelPolicy(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** True for kinds that must go by email regardless of devices and overrides. */
    public static boolean isAlwaysEmail(String type) {
        if (type == null) return false;
        String t = type.trim().toUpperCase(Locale.ROOT);
        return ALWAYS_EMAIL.contains(t) || t.startsWith("AUTH_") || t.startsWith("SECURITY_") || t.startsWith("LEGAL_");
    }

    private void refresh() {
        if (System.currentTimeMillis() - cachedAt < CACHE_MS) return;
        try {
            smsOn = flag("notify.sms_enabled");
            whatsappOn = flag("notify.whatsapp_enabled");
        } catch (Exception e) {
            smsOn = false;   // unreadable settings mean "off"
            whatsappOn = false;
        }
        cachedAt = System.currentTimeMillis();
    }

    private boolean flag(String key) {
        List<String> v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
        return !v.isEmpty() && "true".equalsIgnoreCase(String.valueOf(v.get(0)).trim());
    }

    public void invalidate() {
        cachedAt = 0;
    }

    /** Channels the platform itself offers: EMAIL and PUSH always, SMS / WhatsApp only when the admin turned them on. */
    public Set<Channel> platformChannels() {
        refresh();
        Set<Channel> s = EnumSet.of(Channel.EMAIL, Channel.PUSH);
        if (smsOn) s.add(Channel.SMS);
        if (whatsappOn) s.add(Channel.WHATSAPP);
        return s;
    }

    public boolean platformAllows(Channel c) {
        return platformChannels().contains(c);
    }

    /** The admin's override for a salon: {push, email}, or null when the platform default applies. */
    public boolean[] override(Long businessId) {
        if (businessId == null) return null;
        try {
            List<boolean[]> rows = jdbc.query(
                    "SELECT push_enabled, email_enabled FROM business_notification_channel_overrides WHERE business_id = ?",
                    (rs, i) -> new boolean[] {rs.getBoolean(1), rs.getBoolean(2)}, businessId);
            return rows.isEmpty() ? null : rows.get(0);
        } catch (Exception e) {
            log.warn("Channel override of business {} unreadable, using the platform default: {}", businessId, e.toString());
            return null;
        }
    }

    /** What is in effect for a salon: the platform set intersected with the admin's override. */
    public Set<Channel> allowedChannels(Long businessId) {
        return intersect(platformChannels(), override(businessId));
    }

    static Set<Channel> intersect(Set<Channel> platform, boolean[] override) {
        Set<Channel> s = EnumSet.noneOf(Channel.class);
        s.addAll(platform);
        if (override != null) {
            if (!override[0]) s.remove(Channel.PUSH);
            if (!override[1]) s.remove(Channel.EMAIL);
        }
        return s;
    }

    public boolean pushAllowed(Long businessId) {
        return allowedChannels(businessId).contains(Channel.PUSH);
    }

    public boolean smsAllowed(Long businessId) {
        return allowedChannels(businessId).contains(Channel.SMS);
    }

    public boolean emailAllowed(Long businessId) {
        return allowedChannels(businessId).contains(Channel.EMAIL);
    }

    /** Whether the person has the mobile app: an active phone token of the right app. Web push does not count. */
    public boolean hasMobileDevice(String email, Audience audience) {
        if (email == null || email.isBlank()) return false;
        String app = audience == Audience.CUSTOMER ? "app = 'CUSTOMER'" : "(app IS NULL OR app <> 'CUSTOMER')";
        try {
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM device_tokens WHERE LOWER(owner_email) = LOWER(?) AND active "
                    + "AND UPPER(platform) IN ('IOS','ANDROID') AND " + app, Integer.class, email.trim());
            return n != null && n > 0;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * The pure rule. Always-email kinds are EMAIL. Otherwise PUSH when it is allowed and the person has the
     * app, else EMAIL when allowed, else null (the admin has closed every channel that could carry it).
     */
    public static Channel choose(Set<Channel> allowed, boolean hasMobileDevice, boolean alwaysEmail) {
        if (alwaysEmail) return Channel.EMAIL;
        if (allowed.contains(Channel.PUSH) && hasMobileDevice) return Channel.PUSH;
        if (allowed.contains(Channel.EMAIL)) return Channel.EMAIL;
        return null;   // SMS and WhatsApp are never a fallback: there is no provider behind them yet
    }

    /** The single resolution step used by the notification paths. businessId may be null (no salon context). */
    public Channel resolve(Long businessId, String recipientEmail, Audience audience, String type) {
        boolean always = isAlwaysEmail(type);
        if (always) return Channel.EMAIL;
        Set<Channel> allowed = businessId == null ? platformChannels() : allowedChannels(businessId);
        return choose(allowed, allowed.contains(Channel.PUSH) && hasMobileDevice(recipientEmail, audience), false);
    }
}
