package com.booksy.business.service;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** FG-W3-08: the health and safety practices a salon can tick on its profile. */
public final class HealthSafety {

    public static final List<String> CODES = List.of("STERILIZATION", "DISPOSABLE_TOOLS", "SINGLE_USE_LINEN", "HAND_HYGIENE");

    private HealthSafety() {}

    /** Stored form: the known codes, comma-separated. Null stays null (field absent). */
    public static String normalize(String raw) {
        if (raw == null) return null;
        return String.join(",", parse(raw));
    }

    /** Known codes only; anything else (typos, old values) is dropped. */
    public static List<String> parse(String raw) {
        if (raw == null || raw.isBlank()) return List.of();
        return Arrays.stream(raw.split(","))
                .map(s -> s.trim().toUpperCase(Locale.ROOT))
                .filter(CODES::contains)
                .distinct()
                .toList();
    }
}
