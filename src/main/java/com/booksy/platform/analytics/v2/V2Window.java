package com.booksy.platform.analytics.v2;

import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * The window of an analytics v2 call. Days are Baku days; instants are UTC wall times like the
 * {@code created_at} columns. {@code from}/{@code to} are inclusive.
 *
 * @param week  series grain: ISO weeks (Monday start) instead of days
 * @param onlineOnly bookings scope: customer-made (online) bookings only
 */
public record V2Window(LocalDate from, LocalDate to, boolean includeTest, boolean compare, boolean week, boolean onlineOnly) {

    public static final ZoneId ZONE = ZoneId.of("Asia/Baku");
    public static final int ALL_DAYS = 366;
    public static final int MAX_DAYS = 400;

    public static LocalDate today() {
        return LocalDate.now(ZONE);
    }

    /** Parses the shared query parameters; throws IllegalArgumentException with a readable message. */
    public static V2Window parse(String range, LocalDate from, LocalDate to, boolean includeTest, boolean compare,
            String grain, String scope, int defaultDays, LocalDate today) {
        LocalDate t = to == null ? today : to;
        LocalDate f;
        if (from != null) {
            f = from;
        } else {
            int days;
            String r = range == null || range.isBlank() ? String.valueOf(defaultDays) : range.trim().toLowerCase();
            if (r.equals("all")) days = ALL_DAYS;
            else {
                try {
                    days = Integer.parseInt(r);
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("range 1, 7, 30, 90 və ya all olmalıdır");
                }
                if (days != 1 && days != 7 && days != 30 && days != 90) throw new IllegalArgumentException("range 1, 7, 30, 90 və ya all olmalıdır");
            }
            f = t.minusDays(days - 1L);
        }
        if (f.isAfter(t)) throw new IllegalArgumentException("Başlanğıc tarixi sondan sonradır");
        if (f.plusDays(MAX_DAYS).isBefore(t)) throw new IllegalArgumentException("Tarix aralığı çox uzundur");
        long days = t.toEpochDay() - f.toEpochDay() + 1;
        boolean week;
        if (grain == null || grain.isBlank()) week = days > 31;
        else if (grain.equalsIgnoreCase("week")) week = true;
        else if (grain.equalsIgnoreCase("day")) week = false;
        else throw new IllegalArgumentException("grain day və ya week olmalıdır");
        boolean onlineOnly;
        if (scope == null || scope.isBlank() || scope.equalsIgnoreCase("online")) onlineOnly = true;
        else if (scope.equalsIgnoreCase("all")) onlineOnly = false;
        else throw new IllegalArgumentException("scope online və ya all olmalıdır");
        return new V2Window(f, t, includeTest, compare, week, onlineOnly);
    }

    public int days() {
        return (int) (to.toEpochDay() - from.toEpochDay()) + 1;
    }

    public Timestamp start() {
        return utc(from);
    }

    /** Exclusive end. */
    public Timestamp end() {
        return utc(to.plusDays(1));
    }

    public static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }

    /** The equally long window right before this one (same flags, compare off). */
    public V2Window previous() {
        return new V2Window(from.minusDays(days()), from.minusDays(1), includeTest, false, week, onlineOnly);
    }

    public V2Window withWeek(boolean w) {
        return new V2Window(from, to, includeTest, compare, w, onlineOnly);
    }

    /** Whole ISO weeks: the start moves back to its Monday. */
    public V2Window alignedToWeeks() {
        return new V2Window(weekStart(from), to, includeTest, compare, true, onlineOnly);
    }

    public static LocalDate weekStart(LocalDate d) {
        return d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }

    /** Bucket starts of the series, in order: every day, or every ISO week touching the window. */
    public List<LocalDate> buckets() {
        List<LocalDate> out = new ArrayList<>();
        if (!week) {
            for (LocalDate d = from; !d.isAfter(to); d = d.plusDays(1)) out.add(d);
        } else {
            for (LocalDate d = weekStart(from); !d.isAfter(to); d = d.plusWeeks(1)) out.add(d);
        }
        return out;
    }

    public LocalDate bucketOf(LocalDate d) {
        return week ? weekStart(d) : d;
    }

    /** SQL expression for the bucket of a date expression. */
    public String bucketSql(String dateExpr) {
        return week ? "date_trunc('week', " + dateExpr + ")::date" : "(" + dateExpr + ")::date";
    }

    /** Cache key part. */
    public String key() {
        return from + "|" + to + "|" + includeTest + "|" + compare + "|" + week + "|" + onlineOnly;
    }
}
