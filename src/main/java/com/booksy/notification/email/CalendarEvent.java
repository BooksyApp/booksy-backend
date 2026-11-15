package com.booksy.notification.email;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * One visit as a calendar event: an .ics file attached to the email (Apple Mail, Outlook
 * and most phones offer "add" straight from it) and a Google Calendar link for the
 * "Add to calendar" text link (Gmail users). The site's own .ics download needs the
 * customer's sign-in, which an email link cannot carry.
 */
public record CalendarEvent(String uid, String title, String location, String description, String url,
                            LocalDate date, LocalTime start, LocalTime end, String timezone) {

    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'");

    private ZonedDateTime at(LocalTime t) {
        ZoneId zone;
        try {
            zone = timezone == null || timezone.isBlank() ? ZoneId.of("Asia/Baku") : ZoneId.of(timezone);
        } catch (Exception e) {
            zone = ZoneId.of("Asia/Baku");
        }
        return ZonedDateTime.of(date, t, zone).withZoneSameInstant(ZoneOffset.UTC);
    }

    private boolean usable() {
        return date != null && start != null;
    }

    private LocalTime endOrHour() {
        return end != null && end.isAfter(start) ? end : start.plusHours(1);
    }

    public String ics() {
        if (!usable()) return null;
        String nl = "\r\n";
        StringBuilder b = new StringBuilder()
                .append("BEGIN:VCALENDAR").append(nl)
                .append("VERSION:2.0").append(nl)
                .append("PRODID:-//booqi//booking//EN").append(nl)
                .append("CALSCALE:GREGORIAN").append(nl)
                .append("METHOD:PUBLISH").append(nl)
                .append("BEGIN:VEVENT").append(nl)
                .append("UID:").append(uid == null ? "booking" : uid).append("@booqi").append(nl)
                .append("DTSTAMP:").append(ZonedDateTime.now(ZoneOffset.UTC).format(UTC)).append(nl)
                .append("DTSTART:").append(at(start).format(UTC)).append(nl)
                .append("DTEND:").append(at(endOrHour()).format(UTC)).append(nl)
                .append(fold("SUMMARY:" + escape(title))).append(nl);
        if (location != null && !location.isBlank()) b.append(fold("LOCATION:" + escape(location))).append(nl);
        if (description != null && !description.isBlank()) b.append(fold("DESCRIPTION:" + escape(description))).append(nl);
        if (url != null && !url.isBlank()) b.append(fold("URL:" + url)).append(nl);
        return b.append("END:VEVENT").append(nl).append("END:VCALENDAR").append(nl).toString();
    }

    public String googleUrl() {
        if (!usable()) return null;
        return "https://calendar.google.com/calendar/render?action=TEMPLATE"
                + "&text=" + enc(title)
                + "&dates=" + at(start).format(UTC) + "/" + at(endOrHour()).format(UTC)
                + (location == null || location.isBlank() ? "" : "&location=" + enc(location))
                + (url == null || url.isBlank() ? "" : "&details=" + enc(url));
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private static String escape(String s) {
        return (s == null ? "" : s).replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,")
                .replace("\r\n", "\\n").replace("\n", "\\n");
    }

    /** RFC 5545: lines over 75 octets continue on the next line after a space. */
    private static String fold(String line) {
        byte[] bytes = line.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= 75) return line;
        StringBuilder out = new StringBuilder();
        int count = 0;
        for (int i = 0; i < line.length(); ) {
            int cp = line.codePointAt(i);
            int len = new String(Character.toChars(cp)).getBytes(StandardCharsets.UTF_8).length;
            if (count + len > 74) {
                out.append("\r\n ");
                count = 1;
            }
            out.appendCodePoint(cp);
            count += len;
            i += Character.charCount(cp);
        }
        return out.toString();
    }
}
