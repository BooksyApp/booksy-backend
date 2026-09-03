package com.booksy.platform;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Startup credential sanity check (#226).
 *
 * Several credentials default to weak or empty values so a bare `mvn spring-boot:run`
 * works locally. Outside a dev/test/local profile that is a real risk, so this:
 *  - refuses to start if the datasource password is blank;
 *  - loudly WARNs if it is still the built-in "postgres" (a hard failure here would
 *    be worse than a warning in the locked-down networks where that is sometimes
 *    deliberately used).
 * The JWT secret has its own harder guard in {@link com.booksy.platform.security.JwtSecretGuard}.
 */
@Component
@Slf4j
public class StartupCredentialGuard {

    private static final Set<String> NON_PROD = Set.of("dev", "test", "local", "it");

    @Value("${spring.datasource.password:}")
    private String dbPassword;

    private final Environment env;

    public StartupCredentialGuard(Environment env) {
        this.env = env;
    }

    @PostConstruct
    void check() {
        boolean nonProd = java.util.Arrays.stream(env.getActiveProfiles())
                .map(String::toLowerCase).anyMatch(NON_PROD::contains);
        if (nonProd) return;

        if (dbPassword == null || dbPassword.isBlank()) {
            throw new IllegalStateException(
                    "spring.datasource.password is not set — refusing to start without a database password "
                            + "(or run with the 'dev'/'test'/'local' profile).");
        }
        if ("postgres".equals(dbPassword)) {
            log.warn("spring.datasource.password is still the default 'postgres' — set a real "
                    + "SPRING_DATASOURCE_PASSWORD in production.");
        }
    }
}
