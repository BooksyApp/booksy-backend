package com.booksy.booking.util;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * #284: minimal hand-rolled RFC 5545 (iCalendar) writer — just enough to produce a
 * valid VCALENDAR/VEVENT feed for "subscribe to my calendar" / "add to my calendar"
 * use cases. Deliberately not a library dependency: the subset of the format this
 * needs (a handful of flat text properties per event) doesn't warrant one.
 */
public final class IcsWriter {

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss");

    private IcsWriter() {}

    public record Event(String uid, String summary, String description, LocalDate date, LocalTime start, LocalTime end) {}

    public static String write(List<Event> events) {
        StringBuilder sb = new StringBuilder();
        sb.append("BEGIN:VCALENDAR\r\n");
        sb.append("VERSION:2.0\r\n");
        sb.append("PRODID:-//Booksy//Appointments//EN\r\n");
        sb.append("CALSCALE:GREGORIAN\r\n");
        for (Event e : events) {
            sb.append("BEGIN:VEVENT\r\n");
            sb.append("UID:").append(escape(e.uid())).append("\r\n");
            sb.append("DTSTAMP:").append(LocalDateTime.now().format(STAMP)).append("\r\n");
            sb.append("DTSTART:").append(LocalDateTime.of(e.date(), e.start()).format(STAMP)).append("\r\n");
            sb.append("DTEND:").append(LocalDateTime.of(e.date(), e.end()).format(STAMP)).append("\r\n");
            sb.append("SUMMARY:").append(escape(e.summary())).append("\r\n");
            if (e.description() != null && !e.description().isBlank()) {
                sb.append("DESCRIPTION:").append(escape(e.description())).append("\r\n");
            }
            sb.append("END:VEVENT\r\n");
        }
        sb.append("END:VCALENDAR\r\n");
        return sb.toString();
    }

    /** RFC 5545 §3.3.11: backslash-escape commas, semicolons, backslashes, and newlines. */
    private static String escape(String s) {
        if (s == null) return "";
        return s.replace("\\", "\\\\").replace(",", "\\,").replace(";", "\\;")
                .replace("\r\n", "\\n").replace("\n", "\\n");
    }
}
