package com.booksy.platform.security;

import java.time.Duration;
import java.time.Instant;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Whether a signed-in user's tokens are still good: account active, and the token issued
 * after the last "end all sessions". Cached for a minute per user (every request asks);
 * {@link #revokeAll} and {@link #forget} make a change take effect at once.
 */
@Component
public class UserSessionState {

    /** active, and tokens issued at or before validAfter are dead (null = no cut-off). */
    record State(boolean active, Instant validAfter) {}

    private final JdbcTemplate jdbc;
    private final Cache<Long, State> cache = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofSeconds(60))
            .maximumSize(50_000)
            .build();

    public UserSessionState(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    State of(long userId) {
        State cached = cache.getIfPresent(userId);
        if (cached != null) return cached;
        State s = jdbc.query("SELECT is_active, sessions_valid_after FROM users WHERE id = ?",
                rs -> rs.next()
                        ? new State(rs.getBoolean(1),
                                rs.getTimestamp(2) == null ? null : rs.getTimestamp(2).toInstant())
                        : new State(false, null),
                userId);
        cache.put(userId, s);
        return s;
    }

    /** Every token this user holds right now stops working. */
    public void revokeAll(long userId) {
        jdbc.update("UPDATE users SET sessions_valid_after = NOW() WHERE id = ?", userId);
        cache.invalidate(userId);
    }

    /** Re-read the user on their next request (e.g. after deactivation). */
    public void forget(long userId) {
        cache.invalidate(userId);
    }
}
