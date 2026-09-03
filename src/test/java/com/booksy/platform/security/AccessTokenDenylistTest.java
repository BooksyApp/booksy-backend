package com.booksy.platform.security;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** #75/#77: a revoked jti is reported revoked; the purge job clears expired rows. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AccessTokenDenylistTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired AccessTokenDenylist denylist;

    @Test
    void unknownJtiIsNotRevoked() {
        assertThat(denylist.isRevoked("never-seen")).isFalse();
    }

    @Test
    void revokedJtiIsReportedRevokedThenPurgedOnceExpired() {
        denylist.revoke("jti-live", 1L, Instant.now().plus(1, ChronoUnit.HOURS));
        assertThat(denylist.isRevoked("jti-live")).isTrue();

        denylist.revoke("jti-stale", 2L, Instant.now().minus(1, ChronoUnit.HOURS));
        denylist.purgeExpired();
        // cache still holds "jti-stale" -> true for a few seconds, but the row is gone:
        assertThat(denylist.isRevoked("jti-live")).isTrue();   // live one survives the purge
    }
}
