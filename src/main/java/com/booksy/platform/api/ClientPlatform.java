package com.booksy.platform.api;

import java.util.Locale;

/**
 * Which first-party client sent the request, taken from the optional {@code X-PLATFORM}
 * request header (WEB_BOO, ANDROID_BOO, IOS_BOO).
 *
 * SECURITY: the value is client-supplied and untrusted. It is informational only
 * (analytics, logs, future feature flags) and MUST NEVER be used for an authorization
 * or other security decision.
 *
 * The header is optional: older clients do not send it, and a missing or unrecognised
 * value is {@link #UNKNOWN}, never an error.
 */
public enum ClientPlatform {
    WEB_BOO,
    ANDROID_BOO,
    IOS_BOO,
    UNKNOWN;

    /** Tolerant parser: case-insensitive, trimmed; null, blank or unrecognised gives UNKNOWN. */
    public static ClientPlatform parse(String raw) {
        if (raw == null) {
            return UNKNOWN;
        }
        String v = raw.trim().toUpperCase(Locale.ROOT);
        for (ClientPlatform p : values()) {
            if (p != UNKNOWN && p.name().equals(v)) {
                return p;
            }
        }
        return UNKNOWN;
    }
}
