package com.booksy.platform.security;

import java.util.Optional;

/** FG-W5-11: looks an API key up. Implemented by the integration module; used by {@link ApiKeyAuthFilter}. */
public interface ApiKeyAuthenticator {

    /** The key's salon and scopes, or empty for an unknown, malformed or revoked key. */
    Optional<ApiKeyPrincipal> authenticate(String rawKey);
}
