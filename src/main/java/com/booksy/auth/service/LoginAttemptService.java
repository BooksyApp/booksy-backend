package com.booksy.auth.service;

import java.util.Locale;

import jakarta.servlet.http.HttpServletRequest;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.booksy.platform.security.AppAudience;
import com.booksy.platform.security.IpOrigin;

/**
 * Records FAILED sign-ins for the back office. The e-mail is kept in full; the IP is never stored, only
 * an origin label. Recording can never break a login: it runs in its own transaction and every error is
 * logged and swallowed.
 */
@Service
@Slf4j
public class LoginAttemptService {

    public static final String NO_ACCOUNT = "NO_ACCOUNT";
    public static final String WRONG_PASSWORD = "WRONG_PASSWORD";
    public static final String LOCKED = "LOCKED";
    public static final String INACTIVE = "INACTIVE";
    public static final String EMAIL_NOT_VERIFIED = "EMAIL_NOT_VERIFIED";

    static final int RETENTION_DAYS = 30;

    private final JdbcTemplate jdbc;
    private final boolean trustForwardedFor;

    public LoginAttemptService(JdbcTemplate jdbc,
            @Value("${rate-limit.trust-forwarded-for:true}") boolean trustForwardedFor) {
        this.jdbc = jdbc;
        this.trustForwardedFor = trustForwardedFor;
    }

    /** Never throws. {@code audience} is the app the client asked to sign in to (web/hub/admin), if any. */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void record(String typed, String reason, String audience, Long userId) {
        try {
            HttpServletRequest req = currentRequest();
            String ua = req == null ? null : req.getHeader("User-Agent");
            String version = req == null ? null : clip(firstNonBlank(req.getHeader("X-App-Version"),
                    req.getHeader("X-Client-Version")), 32);
            String origin = IpOrigin.label(IpOrigin.clientIp(req, trustForwardedFor));
            jdbc.update("INSERT INTO login_attempts (email, reason, app, app_version, user_agent, origin, user_id) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                    clip(typed == null ? null : typed.trim().toLowerCase(Locale.ROOT), 255), reason,
                    appOf(audience, ua), version, clip(ua, 200), origin, userId);
        } catch (RuntimeException e) {
            log.warn("Could not record login attempt: {}", e.toString());
        }
    }

    /** Native app first (okhttp / CFNetwork), else the audience the client named, else a browser = web. */
    static String appOf(String audience, String ua) {
        String u = ua == null ? "" : ua.toLowerCase(Locale.ROOT);
        if (u.contains("okhttp")) return "android";
        if (u.contains("cfnetwork")) return "ios";
        String a = audience == null ? "" : audience.trim().toLowerCase(Locale.ROOT);
        if (a.equals(AppAudience.WEB) || a.equals(AppAudience.HUB) || a.equals(AppAudience.ADMIN)) return a;
        return "web";
    }

    @Scheduled(cron = "${auth.login-attempts-purge-cron:0 40 3 * * *}")
    @SchedulerLock(name = "loginAttemptsPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void purgeOld() {
        int n = jdbc.update("DELETE FROM login_attempts WHERE created_at < now() - make_interval(days => ?)",
                RETENTION_DAYS);
        if (n > 0) log.info("Purged {} login attempt row(s) older than {} days", n, RETENTION_DAYS);
    }

    private static HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes s ? s.getRequest() : null;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a.trim() : b != null && !b.isBlank() ? b.trim() : null;
    }

    private static String clip(String v, int max) {
        return v == null ? null : v.length() <= max ? v : v.substring(0, max);
    }
}
