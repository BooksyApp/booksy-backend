package com.booksy.platform.web;

import java.util.Optional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * #160: replay-safe POST creates. A caller passes an {@code Idempotency-Key} header;
 * the first successful create records {@code (scope, key) -> resourceId} and every retry
 * with the same key gets that same resource back instead of a duplicate.
 *
 * A blank / absent key disables the mechanism for that request (unchanged behaviour).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class IdempotencyGuard {

    private final JdbcTemplate jdbc;

    /** The resource id a previous request with this key produced, if any. */
    public Optional<Long> lookup(String scope, String key) {
        if (key == null || key.isBlank()) {
            return Optional.empty();
        }
        try {
            Long id = jdbc.queryForObject(
                    "SELECT response_id FROM idempotency_keys WHERE scope = ? AND idem_key = ?",
                    Long.class, scope, key.trim());
            return Optional.ofNullable(id);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    /** Record that this key produced {@code resourceId}. Races (two concurrent creates) are ignored. */
    public void record(String scope, String key, long resourceId) {
        if (key == null || key.isBlank()) {
            return;
        }
        jdbc.update("INSERT INTO idempotency_keys (scope, idem_key, response_id, created_at) " +
                    "VALUES (?, ?, ?, NOW()) ON CONFLICT (scope, idem_key) DO NOTHING",
                scope, key.trim(), resourceId);
    }

    @Scheduled(cron = "${idempotency.purge-cron:0 45 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "idempotencyPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void purgeOld() {
        int n = jdbc.update("DELETE FROM idempotency_keys WHERE created_at < NOW() - INTERVAL '30 days'");
        if (n > 0) {
            log.info("Purged {} idempotency-key row(s) older than 30 days", n);
        }
    }
}
