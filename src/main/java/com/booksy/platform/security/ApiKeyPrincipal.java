package com.booksy.platform.security;

import java.util.Set;
import java.util.UUID;

/** FG-W5-11: who an open-API request is: one key of one salon, with the scopes it was given. */
public record ApiKeyPrincipal(UUID keyId, long businessId, Set<String> scopes) {

    public boolean has(String scope) {
        return scopes.contains(scope);
    }
}
