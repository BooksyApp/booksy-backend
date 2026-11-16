package com.booksy.platform.impersonation;

import java.time.Instant;
import java.util.Optional;

/** Where one-time impersonation codes live. {@link #consume} must be atomic: one winner per code. */
public interface ImpersonationCodeStore {

    void save(String codeHash, long userId, Long businessId, String actor, String reason, Instant expiresAt);

    /** Marks the code used and returns what it was for — only if unused and not expired at {@code now}. */
    Optional<Claim> consume(String codeHash, Instant now);

    record Claim(long userId, Long businessId, String actor) {}
}
