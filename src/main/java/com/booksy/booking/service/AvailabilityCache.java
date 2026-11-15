package com.booksy.booking.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.function.Supplier;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.booksy.booking.dto.DailySlots;

/**
 * Short-lived cache of computed free times for the public read paths (slots, staff
 * availability, a salon page's "next free").
 *
 * <p>Correctness comes from the key, not from the TTL: every key carries the salon's
 * availability version (V134), which database triggers bump in the same transaction as any
 * change to bookable time. Reading the version first and computing after means an entry can
 * only ever be stored under a version that is already out of date — never a new version with
 * old data. The TTL (30 s) only bounds time-of-day drift (the minimum-notice cut-off moves
 * with the clock) and memory.
 *
 * <p>The cache is never consulted when a booking is made: {@code requireOfferedSlot} and the
 * guarded insert ({@code WHERE NOT EXISTS} + {@code no_overlap_booking}) work on live data, so
 * the worst a stale answer can do is offer a time that is then refused with a clear 409.
 *
 * <p>Storage: Redis when a {@link StringRedisTemplate} exists (shared across instances),
 * otherwise in-process Caffeine (the prod profile runs without Redis). Both are correct for
 * any number of instances because invalidation is by version, not by delete.
 */
@Slf4j
@Service
public class AvailabilityCache {

    static final Duration TTL = Duration.ofSeconds(30);
    private static final String PREFIX = "avail:v1:";

    private final JdbcTemplate jdbc;
    private final AvailabilityCalculationService calculator;
    private final ObjectMapper json;
    private final StringRedisTemplate redis;
    private final Cache<String, String> local =
            Caffeine.newBuilder().expireAfterWrite(TTL).maximumSize(20_000).build();

    public AvailabilityCache(JdbcTemplate jdbc, AvailabilityCalculationService calculator, ObjectMapper json,
            ObjectProvider<StringRedisTemplate> redis) {
        this.jdbc = jdbc;
        this.calculator = calculator;
        this.json = json;
        this.redis = redis.getIfAvailable();
    }

    /** The salon's current availability version (0 before its first change). */
    public long version(long businessId) {
        List<Long> v = jdbc.queryForList(
                "SELECT version FROM availability_versions WHERE business_id = ?", Long.class, businessId);
        return v.isEmpty() || v.get(0) == null ? 0L : v.get(0);
    }

    /** {@link AvailabilityCalculationService#calculateDailySlots} through the cache. Read paths only. */
    public DailySlots dailySlots(int studioId, int serviceId, LocalDate date, Integer staffId, int extraMinutes,
            String holderKey) {
        String sub = "slots:" + serviceId + ":" + Math.max(0, extraMinutes) + ":" + (staffId == null ? "any" : staffId)
                + ":" + date + ":" + holder(holderKey);
        return getOrCompute(studioId, sub, new TypeReference<DailySlots>() {},
                () -> calculator.calculateDailySlots(studioId, serviceId, date, staffId, extraMinutes, holderKey));
    }

    public DailySlots dailySlots(int studioId, int serviceId, LocalDate date, Integer staffId) {
        return dailySlots(studioId, serviceId, date, staffId, 0, null);
    }

    /**
     * Any JSON-serialisable answer derived from availability, keyed under the salon's
     * current version. The version is read before {@code compute} runs.
     */
    public <T> T getOrCompute(long businessId, String subKey, TypeReference<T> type, Supplier<T> compute) {
        String key = PREFIX + businessId + ":" + version(businessId) + ":" + subKey;
        String hit = read(key);
        if (hit != null) {
            try {
                return json.readValue(hit, type);
            } catch (Exception e) {
                log.debug("Unreadable availability cache entry {}: {}", key, e.toString());
            }
        }
        T value = compute.get();
        if (value != null) {
            try {
                write(key, json.writeValueAsString(value));
            } catch (Exception e) {
                log.debug("Availability cache write failed {}: {}", key, e.toString());
            }
        }
        return value;
    }

    private String read(String key) {
        if (redis != null) {
            try {
                return redis.opsForValue().get(key);
            } catch (Exception e) {
                log.debug("Redis read failed, using local cache: {}", e.toString());
            }
        }
        return local.getIfPresent(key);
    }

    private void write(String key, String value) {
        if (redis != null) {
            try {
                redis.opsForValue().set(key, value, TTL);
                return;
            } catch (Exception e) {
                log.debug("Redis write failed, using local cache: {}", e.toString());
            }
        }
        local.put(key, value);
    }

    /** A hold token is a secret of the person holding the slot; only its hash goes in a key. */
    private static String holder(String holderKey) {
        if (holderKey == null || holderKey.isBlank()) return "-";
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(holderKey.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 12);
        } catch (Exception e) {
            return Integer.toHexString(holderKey.hashCode());
        }
    }
}
