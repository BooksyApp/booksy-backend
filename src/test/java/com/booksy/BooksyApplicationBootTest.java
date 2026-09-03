package com.booksy;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Boots the whole Spring context against a real Postgres so that:
 *
 *  - Flyway actually runs {@code classpath:db/migration/V1__baseline.sql} on a fresh,
 *    empty database (#27 — before, the configured location was empty and the app died
 *    at {@code ddl-auto=validate}).
 *  - Hibernate {@code ddl-auto=validate} then checks every {@code @Entity}/{@code @Column}
 *    against the Flyway-created schema — this fails if the baseline and the mapped model
 *    disagree, including the {@code services} INT-vs-BIGINT reconciliation (#28).
 *
 * This is also the first test that starts the {@code ApplicationContext} at all
 * (#64 / #68 — Testcontainers was declared but unused).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                // The schema/boot check does not need a cache or message broker backend.
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@org.springframework.test.context.ActiveProfiles("test") // JwtSecretGuard (#23) allows the dev default only under a dev/test profile
@Testcontainers(disabledWithoutDocker = true)
class BooksyApplicationBootTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        // Explicit: Flyway migrates the fresh DB, Hibernate then validates against it.
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Test
    void contextLoadsAndSchemaValidates() {
        // Reaching here means Flyway migrated a fresh DB and ddl-auto=validate passed.
    }
}
