package com.booksy.platform.security;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * #75 / #77: the access-token kill switch. A revoked jti is rejected by the edge and
 * Spring-Security JWT filters. Reads are cached for a few seconds so the check costs a
 * cache hit on the hot path, not a query per request; a revoke takes effect immediately
 * on the node that performs it and within the cache TTL everywhere else.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class AccessTokenDenylist {

    private final JdbcTemplate jdbc;

    private final Cache<String, Boolean> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(15))
            .maximumSize(100_000)
            .build();

    /** True if this access-token jti has been revoked (fails open on a DB error). */
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        Boolean cached = cache.getIfPresent(jti);
        if (cached != null) {
            return cached;
        }
        boolean revoked;
        try {
            Boolean v = jdbc.query(
                    "SELECT EXISTS(SELECT 1 FROM revoked_access_tokens WHERE jti = ?)",
                    rs -> rs.next() && rs.getBoolean(1), jti);
            revoked = Boolean.TRUE.equals(v);
        } catch (Exception e) {
            // Availability over strictness — don't lock everyone out on a DB blip; don't cache.
            log.warn("Denylist check failed for a token — allowing this request: {}", e.toString());
            return false;
        }
        cache.put(jti, revoked);
        return revoked;
    }

    /** Revoke an access token by jti until it would have expired anyway. */
    public void revoke(String jti, Long userId, Instant expiresAt) {
        if (jti == null || jti.isBlank() || expiresAt == null) {
            return;
        }
        jdbc.update("INSERT INTO revoked_access_tokens (jti, user_id, expires_at, revoked_at) " +
                    "VALUES (?, ?, ?, NOW()) ON CONFLICT (jti) DO NOTHING",
                jti, userId, Timestamp.from(expiresAt));
        cache.put(jti, Boolean.TRUE);   // immediate on this node
        log.info("Access token revoked (jti ...{}, user {})",
                jti.length() > 6 ? jti.substring(jti.length() - 6) : jti, userId);
    }

    /** Drop rows for tokens that have expired — they can't be replayed any more. */
    @Scheduled(cron = "${auth.revoked-token-purge-cron:0 20 3 * * *}")
    @net.javacrumbs.shedlock.spring.annotation.SchedulerLock(name = "revokedTokenPurge", lockAtMostFor = "PT30M", lockAtLeastFor = "PT5M")
    public void purgeExpired() {
        int n = jdbc.update("DELETE FROM revoked_access_tokens WHERE expires_at < NOW()");
        if (n > 0) {
            log.info("Purged {} expired revoked-access-token row(s)", n);
        }
    }
}
