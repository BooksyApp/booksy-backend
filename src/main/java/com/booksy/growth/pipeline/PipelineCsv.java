package com.booksy.growth.pipeline;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Pure helpers for the outreach CSV import: RFC 4180 parser and the column mappings. No Spring, no database. */
final class PipelineCsv {

    private PipelineCsv() {}

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern PHONE = Pattern.compile("\\+?\\d[\\d\\s().-]{7,}\\d");
    private static final Pattern STATUS_TIME = Pattern.compile("(\\d{4}-\\d{2}-\\d{2})(?:[ T](\\d{2}:\\d{2}))?");
    private static final ZoneId BAKU = ZoneId.of("Asia/Baku");

    /** RFC 4180: quoted cells may hold commas, doubled quotes and line breaks; CRLF or LF; a BOM is ignored. */
    static List<List<String>> parse(String text) {
        List<List<String>> rows = new ArrayList<>();
        if (text == null) return rows;
        if (!text.isEmpty() && text.charAt(0) == '﻿') text = text.substring(1);
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        boolean cellStarted = false;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') {
                        cell.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    cell.append(c);
                }
            } else if (c == '"' && cell.length() == 0 && !cellStarted) {
                quoted = true;
                cellStarted = true;
            } else if (c == ',') {
                row.add(cell.toString());
                cell.setLength(0);
                cellStarted = false;
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') i++;
                row.add(cell.toString());
                cell.setLength(0);
                cellStarted = false;
                rows.add(row);
                row = new ArrayList<>();
            } else {
                cell.append(c);
                cellStarted = true;
            }
        }
        if (cell.length() > 0 || cellStarted || !row.isEmpty()) {
            row.add(cell.toString());
            rows.add(row);
        }
        return rows;
    }

    /** Pipeline stage for the status column of the outreach sheets. */
    static String stageFromStatus(String status) {
        String s = status == null ? "" : status.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return "TARGET";
        if (s.contains("replied")) return "REPLIED";
        if (s.contains("skipped")) return "TARGET";
        if (s.contains("sent")) return "WRITTEN";
        return "TARGET";   // replaced with ..., not sent yet, anything else
    }

    /** When the status text says it ("sent 2026-12-03 19:42", Baku time); null when it holds no date. */
    static Instant statusTime(String status) {
        if (status == null) return null;
        Matcher m = STATUS_TIME.matcher(status);
        if (!m.find()) return null;
        String time = m.group(2) == null ? "12:00" : m.group(2);
        try {
            return LocalDateTime.parse(m.group(1) + "T" + time).atZone(BAKU).toInstant();
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** "@elux.barbershop", "https://www.instagram.com/Elux.Barbershop/?hl=az" -> "elux.barbershop"; null when empty. */
    static String handle(String raw) {
        if (raw == null) return null;
        String s = raw.trim();
        if (s.isEmpty()) return null;
        s = s.replaceFirst("(?i)^https?://(www\\.)?instagram\\.com/", "").replaceFirst("(?i)^(www\\.)?instagram\\.com/", "");
        int cut = s.indexOf('?');
        if (cut >= 0) s = s.substring(0, cut);
        cut = s.indexOf('/');
        if (cut >= 0) s = s.substring(0, cut);
        s = s.replaceFirst("^@+", "").trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty() || s.length() > 100 || !s.matches("[a-z0-9._]+")) return null;
        return s;
    }

    /** "1.4K" -> 1400, "22.2K" -> 22200, "1.2M" -> 1200000, "850" -> 850; null when it is not a number. */
    static Integer followers(String raw) {
        if (raw == null) return null;
        String s = raw.trim().toLowerCase(Locale.ROOT).replace(",", ".").replace(" ", "");
        if (s.isEmpty()) return null;
        double mult = 1;
        if (s.endsWith("k")) {
            mult = 1_000;
            s = s.substring(0, s.length() - 1);
        } else if (s.endsWith("m")) {
            mult = 1_000_000;
            s = s.substring(0, s.length() - 1);
        }
        try {
            double v = Double.parseDouble(s) * mult;
            return v < 0 || v > Integer.MAX_VALUE ? null : (int) Math.round(v);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static Integer intOrNull(String raw) {
        try {
            return raw == null || raw.isBlank() ? null : Integer.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    static String email(String contact) {
        if (contact == null) return null;
        Matcher m = EMAIL.matcher(contact);
        return m.find() ? m.group().toLowerCase(Locale.ROOT) : null;
    }

    /** The first phone-looking number of a contact cell ("+994 50 859 90 97 (bio WhatsApp)"), spaces collapsed. */
    static String phone(String contact) {
        if (contact == null) return null;
        String noMail = EMAIL.matcher(contact).replaceAll(" ");
        Matcher m = PHONE.matcher(noMail);
        return m.find() ? m.group().trim().replaceAll("\\s+", " ") : null;
    }
}
