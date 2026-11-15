package com.booksy.platform.security;

import io.jsonwebtoken.Claims;

/** SEC-15: the audience check shared by every place that accepts an access token. */
public final class JwtAudience {

    private JwtAudience() {}

    /** True when {@code expected} is blank (not configured) or the token's aud contains it. */
    public static boolean accepts(Claims claims, String expected) {
        if (expected == null || expected.isBlank()) return true;
        java.util.Set<String> aud = claims.getAudience();
        return aud != null && aud.contains(expected);
    }
}
