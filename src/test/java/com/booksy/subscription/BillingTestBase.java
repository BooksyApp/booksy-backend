package com.booksy.subscription;

import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.platform.payments.billing.BillingProvider;

/**
 * Real Postgres (Flyway migrations, so V193 itself is under test) and a fake billing provider.
 * One container for the whole JVM; every test cleans the rows it creates.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
@Import(BillingTestBase.FakeProviderConfig.class)
public abstract class BillingTestBase {

    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static {
        try {
            POSTGRES.start();
        } catch (RuntimeException e) {
            // no docker: @Testcontainers(disabledWithoutDocker) skips the tests
        }
    }

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> "true");
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @TestConfiguration
    static class FakeProviderConfig {
        @Bean
        @Primary
        FakeBillingProvider fakeBillingProvider() {
            return new FakeBillingProvider();
        }
    }

    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected FakeBillingProvider provider;

    @BeforeEach
    void resetProvider() {
        provider.reset();
    }

    /** A salon (AZ/AZN by default) with an owner; returns its internal id. */
    protected long salon(String name, String country, String currency) {
        Long owner = jdbc.queryForObject(
                "INSERT INTO users (email, password_hash, first_name, last_name, role) VALUES (?, 'x', 'O', 'W', 'BUSINESS_OWNER') RETURNING id",
                Long.class, name.replace(' ', '.') + "@example.test");
        return jdbc.queryForObject(
                "INSERT INTO businesses (name, status, owner_id, country_code, currency) VALUES (?, 'ACTIVE', ?, ?, ?) RETURNING id",
                Long.class, name, owner, country, currency);
    }
}
