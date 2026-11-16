package com.booksy.platform.consent;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

/**
 * Writes the consent log (V127). Part of the shared kernel: sign-up, the privacy screen and
 * the salon's staff all record consent the same way.
 *
 * Never throws — a failed log write must not fail the sign-up or the booking it describes —
 * but a failure is logged loudly, because a missing row is a missing proof.
 */
@Service
public class ConsentLogService {

    private static final Logger log = LoggerFactory.getLogger(ConsentLogService.class);

    /** The wording currently shown; used when a client does not say which version it showed. */
    public static final String CURRENT_TERMS_VERSION = "2026-11-15";

    private final JdbcTemplate jdbc;

    public ConsentLogService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(Long userId, String email, Long businessId, String type, boolean granted,
                       String textVersion, String source) {
        try {
            String ip = null;
            String agent = null;
            if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attrs) {
                var req = attrs.getRequest();
                String fwd = req.getHeader("X-Forwarded-For");
                ip = fwd != null && !fwd.isBlank() ? fwd.split(",")[0].trim() : req.getRemoteAddr();
                agent = req.getHeader("User-Agent");
            }
            jdbc.update(
                    "INSERT INTO consent_log (user_id, email, business_id, consent_type, granted, text_version, "
                            + "source, ip, user_agent) VALUES (?,?,?,?,?,?,?,?,?)",
                    userId, email == null ? null : email.trim().toLowerCase(), businessId, type, granted,
                    textVersion == null || textVersion.isBlank() ? CURRENT_TERMS_VERSION : cut(textVersion, 40),
                    cut(source, 40), cut(ip, 64), cut(agent, 255));
        } catch (Exception e) {
            log.error("Could not write consent log ({} {} for {}): {}", type, granted, com.booksy.platform.LogMask.email(email), e.toString());
        }
    }

    /**
     * SEC-20: the IP and browser are kept as proof of a consent, not forever. After the
     * retention period (CONSENT_IP_RETENTION_DAYS, default 3 years — Legal sets the real
     * value) they are blanked; the consent record itself stays.
     */
    @org.springframework.scheduling.annotation.Scheduled(cron = "${consent.ip-purge-cron:0 40 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "consentIpPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void purgeOldNetworkData() {
        purgeOlderThan(ipRetentionDays);
    }

    int purgeOlderThan(int days) {
        if (days <= 0) return 0;
        try {
            return jdbc.update("UPDATE consent_log SET ip = NULL, user_agent = NULL "
                    + "WHERE (ip IS NOT NULL OR user_agent IS NOT NULL) AND created_at < NOW() - make_interval(days => ?)", days);
        } catch (Exception e) {
            log.warn("Consent log IP purge failed: {}", e.toString());
            return 0;
        }
    }

    @org.springframework.beans.factory.annotation.Value("${consent.ip-retention-days:1095}")
    int ipRetentionDays = 1095;

    /** Terms acceptance also stamps the user row. */
    public void recordTermsAcceptance(Long userId, String email, Long businessId, String textVersion,
                                      String source, boolean salon) {
        record(userId, email, businessId, salon ? "salon_terms" : "terms", true, textVersion, source);
        record(userId, email, businessId, "privacy", true, textVersion, source);
        try {
            jdbc.update("UPDATE users SET terms_accepted_at = now(), terms_version = ? WHERE id = ?",
                    textVersion == null || textVersion.isBlank() ? CURRENT_TERMS_VERSION : cut(textVersion, 40), userId);
        } catch (Exception e) {
            log.error("Could not stamp terms acceptance on user {}: {}", userId, e.toString());
        }
    }

    private static String cut(String s, int max) {
        return s == null ? null : s.length() > max ? s.substring(0, max) : s;
    }
}
