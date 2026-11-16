package com.booksy.notification.service;

import java.time.LocalDate;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.notification.api.MailBudgetApi;

/**
 * Counts today's emails from notification_log (no separate counter) and says how much of
 * the day's budget marketing may still use. Settings live in platform_settings so the
 * admin can raise them when the plan upgrades; the property is the default:
 * mail.daily_limit (MAIL_DAILY_LIMIT, 300), mail.marketing_share_percent (40),
 * mail.campaign_salon_daily_cap (50).
 *
 * Rows routed to the test sink or suppressed (test accounts) never touch the real
 * provider, so they are not counted.
 */
@Service
@Slf4j
public class MailBudgetService implements MailBudgetApi {

    /** notification_log.type values that are marketing; everything else is transactional. */
    public static final String MARKETING_TYPES = "'MARKETING_CAMPAIGN','PLATFORM_BROADCAST'";

    private static final String COUNTED =
            "created_at >= ? AND status <> 'SUPPRESSED' AND COALESCE(routed_to, '') NOT IN ('test_sink','test_suppressed')";

    private final JdbcTemplate jdbc;
    private final int defaultLimit;
    private final int defaultSharePercent;
    private final int defaultSalonCap;

    public MailBudgetService(JdbcTemplate jdbc,
                             @Value("${mail.daily-limit:300}") int defaultLimit,
                             @Value("${mail.marketing-share-percent:40}") int defaultSharePercent,
                             @Value("${mail.campaign-salon-daily-cap:50}") int defaultSalonCap) {
        this.jdbc = jdbc;
        this.defaultLimit = defaultLimit;
        this.defaultSharePercent = defaultSharePercent;
        this.defaultSalonCap = defaultSalonCap;
    }

    @Override
    public int marketingRemainingToday() {
        int limit = setting("mail.daily_limit", defaultLimit);
        int share = Math.max(0, Math.min(100, setting("mail.marketing_share_percent", defaultSharePercent)));
        var since = LocalDate.now().atStartOfDay();
        long marketing = count(since, " AND type IN (" + MARKETING_TYPES + ")");
        long total = count(since, "");
        long byShare = (long) limit * share / 100 - marketing;
        long byTotal = limit - total;   // transactional already used comes off the top
        return (int) Math.max(0, Math.min(byShare, byTotal));
    }

    @Override
    public int campaignCapPerSalonPerDay() {
        return Math.max(0, setting("mail.campaign_salon_daily_cap", defaultSalonCap));
    }

    private long count(java.time.LocalDateTime since, String extra) {
        Long n = jdbc.queryForObject("SELECT COUNT(*) FROM notification_log WHERE " + COUNTED + extra, Long.class, since);
        return n == null ? 0 : n;
    }

    private int setting(String key, int fallback) {
        try {
            var v = jdbc.queryForList("SELECT value FROM platform_settings WHERE key = ?", String.class, key);
            if (!v.isEmpty()) return Integer.parseInt(String.valueOf(v.get(0)).trim());
        } catch (Exception e) {
            log.debug("Setting {} unreadable, using default: {}", key, e.toString());
        }
        return fallback;
    }
}
