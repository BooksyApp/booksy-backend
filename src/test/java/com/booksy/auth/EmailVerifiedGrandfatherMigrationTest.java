package com.booksy.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** V418: every account that existed before email codes is grandfathered as verified. */
@Testcontainers(disabledWithoutDocker = true)
class EmailVerifiedGrandfatherMigrationTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration")
                .target(target)
                .load();
    }

    @Test
    void existingUsersBecomeVerified() {
        flyway("417").migrate();
        JdbcTemplate jdbc = new JdbcTemplate(new DriverManagerDataSource(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword()));
        jdbc.update("INSERT INTO users (email, password_hash, role, email_verified) VALUES "
                + "('appreview@getbooqi.tech', 'x', 'CUSTOMER', FALSE), "
                + "('old-owner@example.test', 'x', 'BUSINESS_OWNER', NULL), "
                + "('ok@example.test', 'x', 'CUSTOMER', TRUE)");

        flyway("418").migrate();

        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE email_verified IS DISTINCT FROM TRUE",
                Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM email_otp_codes", Integer.class)).isZero();
    }
}
