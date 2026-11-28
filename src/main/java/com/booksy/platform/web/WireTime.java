package com.booksy.platform.web;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * M-13: the database keeps zone-less wall-clock timestamps written by the UTC JVM (UtcTimeZoneConfig). Sent as-is
 * ("2026-11-28T15:46:00") a client cannot tell which zone they are in and shows UTC as local time.
 * These render the same moment as an absolute ISO-8601 instant ("2026-11-28T15:46:00Z") that every client
 * converts to its own zone.
 */
public final class WireTime {
    private WireTime() {}

    public static String instant(LocalDateTime t) {
        return t == null ? null : t.toInstant(ZoneOffset.UTC).toString();
    }

    public static String instant(Timestamp t) {
        return t == null ? null : t.toLocalDateTime().toInstant(ZoneOffset.UTC).toString();
    }
}
