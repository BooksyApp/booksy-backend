package com.booksy.business.records;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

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


/** The profit and loss: a chair renter's takings are not revenue; a paid pay run counts once, with its advances. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class WagesAndRenterPnlTest {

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
    @Autowired ExpenseService expenses;

    static final int SALON = 841;
    static final LocalDate DAY = LocalDate.of(2026, 6, 10);

    private double n(Object o) {
        return ((Number) o).doubleValue();
    }

    @Test
    void renterTakingsAreOutOfRevenueAndAPaidPayRunCountsOnceWithItsAdvances() {
        jdbc.update("DELETE FROM payroll_runs WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM sales WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM expenses WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM staff WHERE business_id = ?", SALON);
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon', 'ACTIVE') ON CONFLICT (id) DO NOTHING", SALON);
        long renter = jdbc.queryForObject("INSERT INTO staff (business_id, name) VALUES (?, 'Renter') RETURNING id", Long.class, SALON);
        long own = jdbc.queryForObject("INSERT INTO staff (business_id, name) VALUES (?, 'Own') RETURNING id", Long.class, SALON);
        jdbc.update("INSERT INTO chair_rentals (business_id, staff_id, period, amount, due_day, starts_on) VALUES (?, ?, 'WEEKLY', 50, 1, ?)",
                SALON, renter, DAY.minusDays(30));
        for (long[] s : new long[][] {{own, 100}, {renter, 40}}) {
            jdbc.update("INSERT INTO sales (business_id, staff_id, sale_date, sale_time, subtotal, total, status, payment_method) "
                    + "VALUES (?, ?, ?, TIME '10:00', ?, ?, 'COMPLETED', 'CASH')", SALON, s[0], DAY, s[1], s[1]);
        }
        // a pay run of 50 paid (1000 earned, 950 taken off as advances), its expense written on paying
        long expense = jdbc.queryForObject("INSERT INTO expenses (business_id, category, description, amount, spent_on) "
                + "VALUES (?, 'WAGES', 'Maaş', 50, ?) RETURNING id", Long.class, SALON, DAY.plusDays(2));
        long run = jdbc.queryForObject("INSERT INTO payroll_runs (business_id, period_start, period_end, status, total_amount, expense_id) "
                + "VALUES (?, ?, ?, 'PAID', 50, ?) RETURNING id", Long.class, SALON, DAY.withDayOfMonth(1), DAY.withDayOfMonth(30), expense);
        jdbc.update("INSERT INTO payroll_lines (run_id, staff_id, base_pay, advances, total) VALUES (?, ?, 1000, 950, 50)", run, own);

        Map<String, Object> pl = expenses.profitAndLoss(SALON, DAY.withDayOfMonth(1), DAY.plusDays(20));
        assertThat(n(pl.get("revenue"))).isEqualTo(100.0);
        assertThat(n(pl.get("renterRevenue"))).isEqualTo(40.0);
        assertThat(n(pl.get("wages"))).isEqualTo(1000.0);   // 50 paid + 950 advances
        assertThat(n(pl.get("otherCosts"))).isEqualTo(0.0);   // the paid expense is not counted a second time
        // a window that holds the payment but not the run still does not count it
        Map<String, Object> later = expenses.profitAndLoss(SALON, DAY.plusDays(1), DAY.plusDays(20));
        assertThat(n(later.get("otherCosts"))).isEqualTo(0.0);
    }
}
