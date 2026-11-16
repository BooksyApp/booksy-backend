package com.booksy.platform.retention;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Nightly retention for technical rows that have no business value once they are old
 * (policy: business/data/retention-policy-2026-11-16.md). It never touches bookings,
 * clients, payments, consent or audit rows.
 *
 * <ul>
 *   <li>{@code notification_log.body}: the rendered e-mail (text + HTML + ics, ~8–13 KB of
 *       PII per row) is only needed until the retry job gives up (24 h). After
 *       {@code retention.notification-body-days} it is set to NULL; the row itself (who,
 *       what, when, status) stays until the existing 90-day purge in NotificationService.</li>
 *   <li>{@code impersonation_codes}: 60-second single-use codes. The admin action is kept in
 *       {@code admin_audit}; the code rows go {@code retention.impersonation-code-days} after
 *       they expired.</li>
 * </ul>
 *
 * Idempotent and batched (one short statement per batch, capped per run), so it can run on
 * a big table without a long lock and a second run finds nothing to do.
 */
@Component
@Slf4j
public class DataRetentionJob {

    static final String STRIP_BODIES =
            "UPDATE notification_log SET body = NULL WHERE id IN ("
            + "SELECT id FROM notification_log WHERE body IS NOT NULL "
            + "AND status IN ('SENT','SKIPPED','SUPPRESSED','FAILED') "
            + "AND created_at < NOW() - make_interval(days => ?) "
            + "ORDER BY id LIMIT ?)";

    static final String DELETE_IMPERSONATION_CODES =
            "DELETE FROM impersonation_codes WHERE id IN ("
            + "SELECT id FROM impersonation_codes WHERE expires_at < NOW() - make_interval(days => ?) "
            + "ORDER BY id LIMIT ?)";

    private final JdbcTemplate jdbc;
    private final boolean enabled;
    private final int notificationBodyDays;
    private final int impersonationCodeDays;
    private final int batchSize;
    private final int maxBatches;

    public DataRetentionJob(JdbcTemplate jdbc,
                            @Value("${retention.enabled:true}") boolean enabled,
                            @Value("${retention.notification-body-days:14}") int notificationBodyDays,
                            @Value("${retention.impersonation-code-days:7}") int impersonationCodeDays,
                            @Value("${retention.batch-size:2000}") int batchSize,
                            @Value("${retention.max-batches:100}") int maxBatches) {
        this.jdbc = jdbc;
        this.enabled = enabled;
        // A floor so a typo in config can never strip bodies the retry job still needs.
        this.notificationBodyDays = Math.max(2, notificationBodyDays);
        this.impersonationCodeDays = Math.max(1, impersonationCodeDays);
        this.batchSize = Math.max(1, batchSize);
        this.maxBatches = Math.max(1, maxBatches);
    }

    @Scheduled(cron = "${retention.cron:0 50 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "dataRetention", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void run() {
        if (!enabled) {
            return;
        }
        int bodies = inBatches(STRIP_BODIES, notificationBodyDays);
        int codes = inBatches(DELETE_IMPERSONATION_CODES, impersonationCodeDays);
        if (bodies > 0 || codes > 0) {
            log.info("Data retention: stripped {} notification_log bod(ies) older than {} d, deleted {} impersonation code(s)",
                    bodies, notificationBodyDays, codes);
        }
    }

    int inBatches(String sql, int days) {
        int total = 0;
        for (int i = 0; i < maxBatches; i++) {
            int n = jdbc.update(sql, days, batchSize);
            total += n;
            if (n < batchSize) {
                break;
            }
        }
        return total;
    }
}
