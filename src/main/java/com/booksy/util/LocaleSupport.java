package com.booksy.util;

import java.util.Set;

/**
 * #306: normalizes a client-supplied locale tag to one of the languages we actually
 * ship translations for (see {@code messages*.properties}), defaulting to "en" for
 * anything null, blank, or unsupported — never lets an unrecognised tag reach
 * Spring's {@code MessageSource} and silently fall through in a confusing way.
 */
public final class LocaleSupport {

    public static final String DEFAULT = "en";

    private static final Set<String> SUPPORTED = Set.of("en", "es", "az", "ru");

    private LocaleSupport() {}

    public static String normalize(String locale) {
        if (locale == null || locale.isBlank()) {
            return DEFAULT;
        }
        // Accept a full tag ("es-MX", "en_US") and match on the base language.
        String base = locale.trim().toLowerCase().split("[-_]")[0];
        return SUPPORTED.contains(base) ? base : DEFAULT;
    }
}
