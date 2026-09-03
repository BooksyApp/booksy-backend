package com.booksy.booking;

import com.booksy.booking.controller.AnalyticsController;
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

import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #175: getClients must actually count returning clients — one who has an appointment
 * both inside the window and before it.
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
class AnalyticsReturningClientsTest {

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

    @Autowired JdbcTemplate jdbc;
    @Autowired AnalyticsController analytics;

    private void appt(String email, LocalDate date) {
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, appointment_date, start_time, end_time, status, client_email) " +
                "VALUES (1, 7, 10, ?, TIME '10:00', TIME '11:00', 'CONFIRMED', ?)", date, email);
    }

    @Test
    void countsClientsWhoAlsoVisitedBeforeThePeriod() {
        LocalDate start = LocalDate.of(2026, 6, 1);
        LocalDate end = LocalDate.of(2026, 6, 30);

        appt("returning@x.test", start.minusMonths(2));   // before the window
        appt("returning@x.test", start.plusDays(3));      // inside the window
        appt("brandnew@x.test", start.plusDays(5));       // inside the window only

        @SuppressWarnings("unchecked")
        Map<String, Object> res = analytics.getClients(1, start, end, "UTC");

        assertThat(((Number) res.get("totalClients")).longValue()).isEqualTo(2);
        assertThat(((Number) res.get("returningClients")).longValue()).isEqualTo(1);
        assertThat(((Number) res.get("newClients")).longValue()).isEqualTo(1);
    }
}
