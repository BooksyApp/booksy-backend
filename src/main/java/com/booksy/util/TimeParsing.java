package com.booksy.util;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoField;

/**
 * #140: one place that parses the date / time strings clients send, instead of each
 * controller doing its own {@code substring(0, 5)} truncation (which silently drops
 * seconds and breaks on a single-digit hour or a trailing offset).
 *
 * Accepts {@code H:mm}, {@code HH:mm}, {@code HH:mm:ss}, {@code HH:mm:ss.SSS}, each
 * optionally followed by {@code Z} or {@code ±HH:mm}. A bad value is a 400, not a 500.
 */
public final class TimeParsing {

    private static final DateTimeFormatter TIME = new DateTimeFormatterBuilder()
            .appendValue(ChronoField.HOUR_OF_DAY, 1, 2, java.time.format.SignStyle.NOT_NEGATIVE)
            .appendLiteral(':')
            .appendValue(ChronoField.MINUTE_OF_HOUR, 2)
            .optionalStart().appendLiteral(':').appendValue(ChronoField.SECOND_OF_MINUTE, 2).optionalEnd()
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true).optionalEnd()
            .optionalStart().appendOffsetId().optionalEnd()
            .toFormatter();

    private TimeParsing() {
    }

    /** Parse a wall-clock time; any zone offset is discarded (the DB column is {@code TIME}). */
    public static LocalTime parseTime(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldName + " is required");
        }
        try {
            return LocalTime.from(TIME.parse(raw.trim()));
        } catch (java.time.DateTimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    fieldName + " must be a time like HH:mm or HH:mm:ss");
        }
    }

    /** ISO-8601 date ({@code yyyy-MM-dd}); a bad value is a 400. */
    public static LocalDate parseDate(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldName + " is required");
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, fieldName + " must be a date (yyyy-MM-dd)");
        }
    }
}
