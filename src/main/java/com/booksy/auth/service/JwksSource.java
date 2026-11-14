package com.booksy.auth.service;

import java.security.PublicKey;
import java.util.Optional;

/** Looks up a provider's signing key by key id. A seam so tests can supply their own keys. */
@FunctionalInterface
public interface JwksSource {
    Optional<PublicKey> find(String jwksUrl, String kid);
}
