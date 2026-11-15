package com.booksy.platform;

/**
 * SEC-17: personal data that must not reach logs (and from there Better Stack / Sentry)
 * in full. {@code anna@salon.az} logs as {@code a***@salon.az}; a phone keeps its last 3.
 */
public final class LogMask {

    private LogMask() {}

    public static String email(String e) {
        if (e == null || e.isBlank()) return "?";
        String t = e.trim();
        int at = t.indexOf('@');
        if (at < 0) return phone(t);
        if (at == 0) return "***" + t.substring(at);
        return t.charAt(0) + "***" + t.substring(at);
    }

    public static String phone(String p) {
        if (p == null || p.isBlank()) return "?";
        String digits = p.replaceAll("\\D", "");
        return digits.length() <= 3 ? "***" : "***" + digits.substring(digits.length() - 3);
    }
}
