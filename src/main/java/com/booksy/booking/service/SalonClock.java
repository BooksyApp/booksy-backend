package com.booksy.booking.service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * LR-09: "now" as the salon sees it.
 *
 * <p>Appointment dates and times are naive wall-clock values in the salon's own zone
 * (14:00 means two in the afternoon at the salon), while the JVM runs UTC
 * ({@code UtcTimeZoneConfig}). Comparing them against {@code LocalDateTime.now()} put a
 * Baku salon (UTC+4) four hours behind itself: between 00:00 and 04:00 local the hub
 * accepted bookings for times that had already passed, and reminders went out four
 * hours early. Every "is this in the past / how far ahead" check goes through here.
 *
 * <p>The zone is {@code businesses.timezone}; a missing or unknown value falls back to
 * the launch market's zone ({@link #MARKET_DEFAULT}), never to the server's.
 */
@Component
@Slf4j
public class SalonClock {

    /** Launch market (Azerbaijan). Used only when a salon's own zone is missing or invalid. */
    public static final ZoneId MARKET_DEFAULT = ZoneId.of("Asia/Baku");

    private final JdbcTemplate jdbc;
    private final Clock clock;

    @org.springframework.beans.factory.annotation.Autowired
    public SalonClock(JdbcTemplate jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    SalonClock(JdbcTemplate jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The salon's zone; {@link #MARKET_DEFAULT} when unset, unknown or the lookup fails. */
    public ZoneId zoneOf(long businessId) {
        return zoneOf(jdbc, businessId);
    }

    /** Static form for callers that hold a {@link JdbcTemplate} but not this bean. */
    public static ZoneId zoneOf(JdbcTemplate jdbc, long businessId) {
        try {
            List<String> rows = jdbc.queryForList(
                    "SELECT timezone FROM businesses WHERE id = ?", String.class, businessId);
            return parseZone(rows.isEmpty() ? null : rows.get(0));
        } catch (Exception e) {
            log.warn("Timezone lookup failed for business {}: {}", businessId, e.toString());
            return MARKET_DEFAULT;
        }
    }

    /** The salon's current wall-clock time. */
    public LocalDateTime now(long businessId) {
        return now(zoneOf(businessId), clock);
    }

    /** The salon's current date. */
    public LocalDate today(long businessId) {
        return now(businessId).toLocalDate();
    }

    /** True when {@code date} at {@code time} has already started where the salon is. */
    public boolean isPast(long businessId, LocalDate date, LocalTime time) {
        return isPast(date, time, zoneOf(businessId), clock);
    }

    // ---- pure helpers (unit-tested without Spring) ----

    public static ZoneId parseZone(String tz) {
        if (tz == null || tz.isBlank()) return MARKET_DEFAULT;
        try {
            return ZoneId.of(tz.trim());
        } catch (Exception e) {
            return MARKET_DEFAULT;
        }
    }

    public static LocalDateTime now(ZoneId zone, Clock clock) {
        return LocalDateTime.now(clock.withZone(zone));
    }

    public static boolean isPast(LocalDate date, LocalTime time, ZoneId zone, Clock clock) {
        if (date == null || time == null) return false;
        return LocalDateTime.of(date, time).isBefore(now(zone, clock));
    }

    /** Whole hours from now (salon clock) until {@code date} at {@code time}; negative once started. */
    public static long hoursUntil(LocalDate date, LocalTime time, ZoneId zone, Clock clock) {
        return java.time.Duration.between(now(zone, clock), LocalDateTime.of(date, time)).toHours();
    }

    public long hoursUntil(long businessId, LocalDate date, LocalTime time) {
        return hoursUntil(date, time, zoneOf(businessId), clock);
    }

    /**
     * The salon-local [start, end) window of appointments a reminder pass should pick up:
     * those starting {@code hoursAhead} hours after now, for {@code windowMinutes}.
     */
    public static LocalDateTime[] reminderWindow(ZoneId zone, Clock clock, int hoursAhead, int windowMinutes) {
        LocalDateTime start = now(zone, clock).plusHours(hoursAhead);
        return new LocalDateTime[] {start, start.plusMinutes(windowMinutes)};
    }

    /** The salon's current wall-clock time, for callers without this bean. */
    public static LocalDateTime nowAt(JdbcTemplate jdbc, long businessId) {
        return now(zoneOf(jdbc, businessId), Clock.systemUTC());
    }
}
