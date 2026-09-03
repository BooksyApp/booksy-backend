package com.booksy.booking;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #156: the no_overlap_booking exclusion constraint must ignore staff_id = 0
 * ("unassigned") — two unassigned bookings at the same time are not a conflict —
 * while still preventing a real staff member being double-booked.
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
class AppointmentOverlapConstraintTest {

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

    private void insert(int staffId, String start, String end) {
        jdbc.update("INSERT INTO appointments " +
                "(business_id, staff_id, service_id, appointment_date, start_time, end_time, status) " +
                "VALUES (1, ?, 10, ?, ?, ?, 'CONFIRMED')",
                staffId,
                java.time.LocalDate.of(2026, 10, 1),
                java.time.LocalTime.parse(start),
                java.time.LocalTime.parse(end));
    }

    @Test
    void twoOverlappingUnassignedBookingsAreAllowed() {
        insert(0, "10:00", "11:00");
        assertThatCode(() -> insert(0, "10:30", "11:30")).doesNotThrowAnyException();
    }

    @Test
    void overlappingBookingsForARealStaffMemberAreRejected() {
        insert(7, "13:00", "14:00");
        assertThatThrownBy(() -> insert(7, "13:30", "14:30"))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
