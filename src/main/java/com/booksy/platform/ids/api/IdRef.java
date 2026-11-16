package com.booksy.platform.ids.api;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * A strictly parsed id coming from a client: a plain decimal number (the legacy internal id,
 * accepted during the migration) or a canonical UUID (the public id). Anything else is not an
 * id. Deliberately stricter than Spring's own conversion, which also accepts {@code 0x2A},
 * {@code #2A}, {@code +42} and non-canonical UUIDs such as {@code 1-2-3-4-5}: an authorization
 * check that parses less than the controller binds is a bypass.
 */
public record IdRef(Long numeric, UUID uuid) {

    private static final Pattern NUMERIC = Pattern.compile("\\d{1,18}");
    private static final Pattern UUID_CANONICAL =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** The parsed id, or {@code null} when {@code raw} is neither a plain number nor a canonical UUID. */
    public static IdRef parse(String raw) {
        if (raw == null) return null;
        if (NUMERIC.matcher(raw).matches()) return new IdRef(Long.parseLong(raw), null);
        if (UUID_CANONICAL.matcher(raw).matches()) return new IdRef(null, UUID.fromString(raw.toLowerCase(Locale.ROOT)));
        return null;
    }

    public static boolean isCanonicalUuid(String raw) {
        return raw != null && UUID_CANONICAL.matcher(raw).matches();
    }

    public boolean isUuid() {
        return uuid != null;
    }
}
