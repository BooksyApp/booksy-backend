package com.booksy.platform.admin;

import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** Pure rules for the settings history: which keys are secret, how they are masked, when a revert is allowed. */
public final class SettingsChangeRules {

    private static final Pattern SECRET_NAME = Pattern.compile("key|secret|token|password|hmac|vapid");

    private SettingsChangeRules() {}

    /** A key whose value must never be stored or returned in clear. */
    public static boolean isSecret(String key, Set<String> writeOnly) {
        if (key == null) return false;
        return writeOnly.contains(key) || SECRET_NAME.matcher(key.toLowerCase(Locale.ROOT)).find();
    }

    /** What is stored for a secret: only a hint (last four characters), never the value. */
    public static String mask(String value) {
        if (value == null || value.isBlank()) return "";
        return "···· " + (value.length() <= 4 ? value : value.substring(value.length() - 4));
    }

    public enum Verdict { OK, MASKED, CURRENT_DIFFERS }

    /** Revert guard: never for masked rows; refused when the live value moved on unless forced. */
    public static Verdict revertVerdict(boolean masked, String current, String recordedNew, boolean force) {
        if (masked) return Verdict.MASKED;
        if (!force && !Objects.equals(norm(current), norm(recordedNew))) return Verdict.CURRENT_DIFFERS;
        return Verdict.OK;
    }

    private static String norm(String s) {
        return s == null ? "" : s;
    }
}
