package com.booksy.platform.ops;

import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import jakarta.servlet.http.HttpServletRequest;

import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import com.booksy.platform.security.IpOrigin;

/**
 * What people type into the customer site's search, for "what do they look for / what finds nothing".
 * Stored: the lower-cased, trimmed, whitespace-collapsed query (80 chars) and the number of results, plus the
 * GOOGLE / APPLE / OTHER origin label. Never stored: IP, user id, device id, user-agent. A query that looks like
 * an e-mail or contains a long digit run (a phone number) is dropped entirely. Writes are fire-and-forget on a
 * small bounded queue: a full queue or a database error is swallowed, so a search can never fail because of this.
 */
@Service
@Slf4j
public class SearchLogService {

    static final int MAX_LEN = 80;
    static final int RETENTION_DAYS = 30;

    private static final Pattern EMAIL = Pattern.compile(".*\\S+@\\S+.*");
    private static final Pattern LONG_DIGITS = Pattern.compile(".*\\d{6,}.*");
    private static final Pattern SPACES = Pattern.compile("\\s+");

    private final JdbcTemplate jdbc;
    private final boolean trustForwardedFor;
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(200), r -> {
                Thread t = new Thread(r, "search-log");
                t.setDaemon(true);
                return t;
            }, new ThreadPoolExecutor.DiscardPolicy());

    public SearchLogService(JdbcTemplate jdbc, @Value("${rate-limit.trust-forwarded-for:true}") boolean trustForwardedFor) {
        this.jdbc = jdbc;
        this.trustForwardedFor = trustForwardedFor;
    }

    /** Normalised query, or null when it must not be stored (too short, e-mail-like, phone-like). */
    static String normalize(String raw) {
        if (raw == null) return null;
        String q = SPACES.matcher(raw.trim().toLowerCase(Locale.ROOT)).replaceAll(" ");
        if (q.length() < 2) return null;
        if (EMAIL.matcher(q).matches() || LONG_DIGITS.matcher(q).matches()) return null;
        return q.length() > MAX_LEN ? q.substring(0, MAX_LEN).trim() : q;
    }

    /** Never throws, never blocks the caller. Call on the request thread (it reads the current request for the origin label). */
    public void record(String rawQuery, int results) {
        try {
            String q = normalize(rawQuery);
            if (q == null) return;
            String origin = IpOrigin.label(IpOrigin.clientIp(currentRequest(), trustForwardedFor));
            pool.execute(() -> {
                try {
                    jdbc.update("INSERT INTO search_log (query_norm, results, origin) VALUES (?, ?, ?)", q, Math.max(0, results), origin);
                } catch (RuntimeException e) {
                    log.debug("search log write failed: {}", e.toString());
                }
            });
        } catch (RuntimeException e) {
            log.debug("search log skipped: {}", e.toString());
        }
    }

    @Scheduled(cron = "${search-log.purge-cron:0 35 3 * * *}")
    @SchedulerLock(name = "searchLogPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void purgeOld() {
        int n = jdbc.update("DELETE FROM search_log WHERE at < now() - make_interval(days => ?)", RETENTION_DAYS);
        if (n > 0) log.info("Purged {} search log row(s) older than {} days", n, RETENTION_DAYS);
    }

    private static HttpServletRequest currentRequest() {
        return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes s ? s.getRequest() : null;
    }
}
