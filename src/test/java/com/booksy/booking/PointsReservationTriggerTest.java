package com.booksy.booking;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * UX-26 / V124: cancelling a booking gives its reserved points back, once, and never when the
 * till has already spent them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class PointsReservationTriggerTest {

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

    @Autowired
    JdbcTemplate jdbc;

    private Long clientId;
    private Long accountId;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (1, 'Test Biz', 'ACTIVE') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (7, 1, 'Test Staff') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (10, 1, 'Test Service', 0) ON CONFLICT (id) DO NOTHING");
        clientId = jdbc.queryForObject("INSERT INTO clients (business_id, first_name, email, status) "
                + "VALUES (1, 'Ann', ?, 'ACTIVE') RETURNING id", Long.class,
                "ann" + System.nanoTime() + "@x.test");
        accountId = jdbc.queryForObject("INSERT INTO loyalty_accounts (business_id, client_id, points_balance) "
                + "VALUES (1, ?, 400) RETURNING id", Long.class, clientId);
    }

    private long reserved(int day, int points, boolean settled) {
        Long id = jdbc.queryForObject("INSERT INTO appointments (business_id, staff_id, service_id, client_id, "
                + "appointment_date, start_time, end_time, status, points_reserved, points_value, points_settled) "
                + "VALUES (1, 7, 10, ?, ?, '10:00', '11:00', 'CONFIRMED', ?, ?, ?) RETURNING id", Long.class,
                clientId, java.time.LocalDate.of(2027, 1, day), points, points / 100.0, settled);
        return id;
    }

    private long balance() {
        return jdbc.queryForObject("SELECT points_balance FROM loyalty_accounts WHERE id = ?", Long.class, accountId);
    }

    @Test
    void cancellingGivesTheReservedPointsBackExactlyOnce() {
        long id = reserved(5, 150, false);

        jdbc.update("UPDATE appointments SET status = 'CANCELLED' WHERE id = ?", id);
        assertThat(balance()).isEqualTo(550L);

        jdbc.update("UPDATE appointments SET status = 'CANCELLED', updated_at = NOW() WHERE id = ?", id);
        assertThat(balance()).isEqualTo(550L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM loyalty_ledger WHERE appointment_id = ? "
                + "AND reason = 'RELEASE_BOOKING'", Integer.class, id)).isEqualTo(1);
    }

    @Test
    void pointsAlreadySpentAtTheTillAreNotGivenBack() {
        long id = reserved(6, 150, true);

        jdbc.update("UPDATE appointments SET status = 'CANCELLED' WHERE id = ?", id);

        assertThat(balance()).isEqualTo(400L);
    }
}
