package com.booksy.platform.security;

import com.booksy.platform.ids.api.IdRef;
import com.booksy.platform.ids.api.PublicIdKind;
import com.booksy.platform.ids.api.PublicIds;

/**
 * UUID phase 2: the access token's {@code userId}/{@code businessId} claims carry public UUIDs.
 * Tokens issued before the switch still carry the number; both are accepted (the token is signed,
 * so the number is ours, not the client's) until they expire. Everything downstream keeps the
 * internal id (X-User-Id header, WS session).
 */
public final class TokenIdentity {

    private TokenIdentity() {}

    /** The internal id a claim stands for, or null when absent/unknown/malformed. */
    public static Long internalId(Object claim, PublicIdKind kind, PublicIds ids) {
        if (claim == null) return null;
        if (claim instanceof Number n) return n.longValue();
        IdRef ref = IdRef.parse(String.valueOf(claim).trim());
        if (ref == null) return null;
        if (!ref.isUuid()) return ref.numeric();
        return ids == null ? null : ids.find(kind, ref.uuid()).orElse(null);
    }
}
