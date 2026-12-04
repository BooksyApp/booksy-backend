package com.booksy.auth.api;

/**
 * Minting a session for someone else, for the platform back office.
 *
 * Published as a contract rather than reached for directly, because issuing a token as
 * another person is the single most sensitive thing in this codebase: it should have one
 * named entry point, and that entry point should be greppable.
 */
public interface AccessTokenApi {

    /**
     * A signed access token for the account with this email, exactly as if they had
     * signed in themselves.
     *
     * @return the token and what it carries, or null when no such account exists
     */
    default IssuedToken issueFor(String email) {
        return issueFor(email, null);
    }

    /**
     * MULTI-ROLE: as {@link #issueFor(String)} for an explicit context. {@code app} is {@code web}, {@code hub} or
     * {@code admin}; null means the account's own app. The role and salon in the answer are that context's legacy ones.
     */
    IssuedToken issueFor(String email, String app);

    /**
     * As {@link #issueFor(String, String)} but opening one named salon (hub context) when the account belongs to
     * several. A null {@code businessId} is the plain form. Null is also returned when the account is not part of
     * that salon, so a stale id never mints a token for someone else's tenant.
     */
    default IssuedToken issueFor(String email, String app, Long businessId) {
        return issueFor(email, app);
    }

    /** What was minted, so the caller can record and route it without parsing the JWT. */
    record IssuedToken(String token, String email, String role, Long userId, Long businessId, String app) {
        public IssuedToken(String token, String email, String role, Long userId, Long businessId) {
            this(token, email, role, userId, businessId, null);
        }
    }
}
