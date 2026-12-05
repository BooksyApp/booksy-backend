package com.booksy.growth.funnel;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * The window of an analytics call: {@code range=1|7|30} (days ending today, Asia/Baku) or an explicit from/to.
 * {@code from} wins over {@code range}. Instants are UTC wall times, like funnel_events.created_at.
 */
public record AnalyticsRange(LocalDate from, LocalDate to) {

    public static AnalyticsRange of(Integer range, LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(FunnelReportService.ZONE);
        LocalDate t = to == null ? today : to;
        LocalDate f;
        if (from != null) {
            f = from;
        } else if (range != null) {
            if (range != 1 && range != 7 && range != 30) throw new IllegalArgumentException("range 1, 7 və ya 30 olmalıdır");
            f = t.minusDays(range - 1L);
        } else {
            f = t.minusDays(6);
        }
        if (f.isAfter(t)) throw new IllegalArgumentException("Başlanğıc tarixi sondan sonradır");
        if (f.plusDays(FunnelReportService.MAX_DAYS).isBefore(t)) throw new IllegalArgumentException("Tarix aralığı çox uzundur");
        return new AnalyticsRange(f, t);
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

    /** The equally long window right before this one. */
    public AnalyticsRange previous() {
        return new AnalyticsRange(from.minusDays(days()), from.minusDays(1));
    }

    static Timestamp utc(LocalDate bakuDay) {
        return Timestamp.valueOf(bakuDay.atStartOfDay(FunnelReportService.ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime());
    }
}
