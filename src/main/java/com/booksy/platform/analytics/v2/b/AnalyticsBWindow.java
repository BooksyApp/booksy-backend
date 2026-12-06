package com.booksy.platform.analytics.v2.b;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * The window of a v2 analytics call: Baku days from..to inclusive. {@code range=1|7|30|90|all} counts days ending
 * today ({@code all} = last 366 days); explicit from/to win. Instants are UTC wall times (the database stores UTC).
 */
public record AnalyticsBWindow(LocalDate from, LocalDate to) {

    public static final ZoneId ZONE = ZoneId.of("Asia/Baku");
    static final int ALL_DAYS = 366;
    static final int MAX_DAYS = 400;

    /** Parses the common params; throws IllegalArgumentException with a short message on bad input. */
    public static AnalyticsBWindow of(String range, LocalDate from, LocalDate to, LocalDate today) {
        LocalDate t = to == null ? today : to;
        LocalDate f;
        if (from != null) {
            f = from;
        } else {
            String r = range == null || range.isBlank() ? "30" : range.trim();
            int days = switch (r) {
                case "1" -> 1;
                case "7" -> 7;
                case "30" -> 30;
                case "90" -> 90;
                case "all" -> ALL_DAYS;
                default -> throw new IllegalArgumentException("range 1, 7, 30, 90 və ya all olmalıdır");
            };
            f = t.minusDays(days - 1L);
        }
        if (f.isAfter(t)) throw new IllegalArgumentException("Başlanğıc tarixi sondan sonradır");
        if (f.plusDays(MAX_DAYS).isBefore(t)) throw new IllegalArgumentException("Tarix aralığı çox uzundur");
        return new AnalyticsBWindow(f, t);
    }

    public int days() {
        return (int) (to.toEpochDay() - from.toEpochDay()) + 1;
    }

    /** The equally long window right before this one. */
    public AnalyticsBWindow previous() {
        return new AnalyticsBWindow(from.minusDays(days()), from.minusDays(1));
    }

    public Timestamp start() {
        return utc(from);
    }

    /** Exclusive end. */
    public Timestamp end() {
        return utc(to.plusDays(1));
    }

    public Date fromDate() {
        return Date.valueOf(from);
    }

    public Date toDate() {
        return Date.valueOf(to);
    }

    /** "day" up to 31 days, else "week" (A's rule); an explicit grain wins when valid. */
    public String grain(String requested) {
        if ("day".equals(requested) || "week".equals(requested)) return requested;
        return days() <= 31 ? "day" : "week";
    }

    /** Bucket start days of the window for a grain (weeks start on Monday; the first bucket may begin before from). */
    public List<LocalDate> buckets(String grain) {
        List<LocalDate> out = new ArrayList<>();
        LocalDate d = "week".equals(grain) ? from.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) : from;
        int step = "week".equals(grain) ? 7 : 1;
        while (!d.isAfter(to)) {
            out.add(d);
            d = d.plusDays(step);
        }
        return out;
    }

    /** The bucket start (day, or the Monday of its week) of a UTC wall-time timestamp, in Baku days. */
    public static LocalDate bucketOf(Timestamp utcWall, String grain) {
        LocalDate day = utcWall.toLocalDateTime().atZone(ZoneOffset.UTC).withZoneSameInstant(ZONE).toLocalDate();
        return "week".equals(grain) ? day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) : day;
    }

    static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}
