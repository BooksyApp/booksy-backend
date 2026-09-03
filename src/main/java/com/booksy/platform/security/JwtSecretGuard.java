package com.booksy.platform.security;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * Fail-fast on the source-committed JWT signing secret (#23).
 *
 * {@code jwt.secret} ships with a built-in fallback so local runs work with no
 * config. If that exact fallback is still in effect when the app starts under
 * anything other than a dev/test/local profile, the HMAC key is public and anyone
 * can mint a {@code role:ADMIN} token — so refuse to start.
 */
@Component
@Slf4j
public class JwtSecretGuard {

    /** Keep in sync with the fallback in application.yml / the @Value defaults. */
    static final String BUILT_IN_DEFAULT = "local-dev-only-secret-change-in-prod!!";
    private static final int MIN_SECRET_LENGTH = 32; // 256-bit minimum for HS256

    private static final List<String> NON_PROD_PROFILES = Arrays.asList("dev", "test", "local", "it");

    @Value("${jwt.secret:}")
    private String jwtSecret;

    private final Environment environment;

    public JwtSecretGuard(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void verify() {
        boolean nonProd = Arrays.stream(environment.getActiveProfiles())
                .map(String::toLowerCase)
                .anyMatch(NON_PROD_PROFILES::contains);

        if (jwtSecret == null || jwtSecret.isBlank()) {
            throw new IllegalStateException("jwt.secret is not set — refusing to start without a JWT signing secret");
        }
        if (BUILT_IN_DEFAULT.equals(jwtSecret)) {
            if (nonProd) {
                log.warn("jwt.secret is the built-in development default — fine for a dev/test profile, NEVER for production");
                return;
            }
            throw new IllegalStateException(
                    "jwt.secret is still the built-in development default. Set JWT_SECRET to a private value "
                            + "(or run with the 'dev'/'test'/'local' profile).");
        }
        if (jwtSecret.length() < MIN_SECRET_LENGTH && !nonProd) {
            throw new IllegalStateException(
                    "jwt.secret is too short (" + jwtSecret.length() + " chars); need at least " + MIN_SECRET_LENGTH);
        }
    }
}
