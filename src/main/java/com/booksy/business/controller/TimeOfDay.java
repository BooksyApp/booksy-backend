package com.booksy.business.controller;

import java.time.LocalTime;
import java.time.ZoneId;

/** Search panel "NƏ VAXT" time-of-day windows (salon-local time). */
final class TimeOfDay {

    /** The launch market's zone (Azerbaijan); salons outside it pass explicit from/to. */
    static final ZoneId MARKET_ZONE = ZoneId.of("Asia/Baku");

    private TimeOfDay() {}

    /** [from, to] for morning (06–12), afternoon (12–17), evening (17–23); null if unknown. */
    static LocalTime[] window(String tod) {
        return switch (tod.trim().toLowerCase()) {
            case "morning" -> new LocalTime[] {LocalTime.of(6, 0), LocalTime.of(12, 0)};
            case "afternoon" -> new LocalTime[] {LocalTime.of(12, 0), LocalTime.of(17, 0)};
            case "evening" -> new LocalTime[] {LocalTime.of(17, 0), LocalTime.of(23, 0)};
            default -> null;
        };
    }
}
