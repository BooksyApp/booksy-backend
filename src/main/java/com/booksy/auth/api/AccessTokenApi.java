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
    IssuedToken issueFor(String email);

    /** What was minted, so the caller can record and route it without parsing the JWT. */
    record IssuedToken(String token, String email, String role, Long userId, Long businessId) {}
}
