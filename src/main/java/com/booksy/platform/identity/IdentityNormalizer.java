package com.booksy.platform.identity;

import java.util.Locale;

import org.springframework.http.HttpStatus;

import com.booksy.platform.web.CodedStatusException;

/**
 * One spelling per person: an email and a phone number belong to exactly one user account,
 * so every place that stores or compares them goes through here first.
 *
 * <p>The SQL in migration V441 mirrors {@link #phone(String)}; change both together.
 */
public final class IdentityNormalizer {

    public static final String EMAIL_TAKEN = "EMAIL_TAKEN";
    public static final String PHONE_TAKEN = "PHONE_TAKEN";

    public static final String EMAIL_TAKEN_MESSAGE = "Bu e-poçt artıq qeydiyyatdadır";
    public static final String PHONE_TAKEN_MESSAGE = "Bu telefon nömrəsi artıq başqa hesaba bağlıdır";

    private IdentityNormalizer() {}

    /** Trimmed and lower-cased; null for null or blank. */
    public static String email(String raw) {
        if (raw == null) return null;
        String t = raw.trim().toLowerCase(Locale.ROOT);
        return t.isEmpty() ? null : t;
    }

    /**
     * E.164-like: a leading "+" and digits only. Azerbaijan is the default country:
     * {@code 0501234567}, {@code 501234567}, {@code 994501234567} and {@code +994 50 123 45 67}
     * all become {@code +994501234567}. Numbers that start with "+" or "00" keep their own
     * country code. Null for null, blank or a value with no digits.
     */
    public static String phone(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        String d = t.replaceAll("[^0-9]", "");
        if (d.isEmpty()) return null;
        if (t.startsWith("+")) return "+" + d;
        if (d.startsWith("00")) return "+" + d.substring(2);
        if (d.startsWith("994") && d.length() == 12) return "+" + d;
        if (d.startsWith("0") && d.length() == 10) return "+994" + d.substring(1);
        if (d.length() == 9) return "+994" + d;
        return "+" + d;
    }

    public static CodedStatusException emailTaken() {
        return new CodedStatusException(HttpStatus.CONFLICT, EMAIL_TAKEN_MESSAGE, EMAIL_TAKEN);
    }

    public static CodedStatusException phoneTaken() {
        return new CodedStatusException(HttpStatus.CONFLICT, PHONE_TAKEN_MESSAGE, PHONE_TAKEN);
    }
}
