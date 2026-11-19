package com.booksy.booking;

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

import com.booksy.booking.service.SalesLedgerService;

/** FG-W5-02: a chair renter's bookings and sales stay out of the salon's revenue reports and show as renter revenue. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class ChairRenterRevenueSplitTest {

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
    @Autowired SalesLedgerService ledger;
    @Autowired com.booksy.booking.service.AnalyticsDashboardService dashboard;
    @Autowired com.booksy.business.records.ExpenseService expenses;

    static final LocalDate DAY = LocalDate.of(2026, 6, 10);
    static final int SALON = 821;

    long renterStaff;
    long ownStaff;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM sales WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM appointments WHERE business_id = ?", SALON);
        jdbc.update("DELETE FROM staff WHERE business_id = ?", SALON);
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon', 'ACTIVE') ON CONFLICT (id) DO NOTHING", SALON);
        renterStaff = jdbc.queryForObject("INSERT INTO staff (business_id, name) VALUES (?, 'Renter') RETURNING id", Long.class, SALON);
        ownStaff = jdbc.queryForObject("INSERT INTO staff (business_id, name) VALUES (?, 'Employee') RETURNING id", Long.class, SALON);
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (8210, ?, 'Cut', 10) ON CONFLICT (id) DO NOTHING", SALON);
        jdbc.update("INSERT INTO chair_rentals (business_id, staff_id, period, amount, due_day, starts_on) VALUES (?, ?, 'WEEKLY', 50, 1, ?)",
                SALON, renterStaff, DAY.minusDays(30));
        sale(ownStaff, 100);
        sale(renterStaff, 40);
    }

    private void sale(long staff, double total) {
        jdbc.update("INSERT INTO sales (business_id, staff_id, sale_date, sale_time, subtotal, total, status, payment_method) "
                + "VALUES (?, ?, ?, TIME '10:00', ?, ?, 'COMPLETED', 'CASH')", SALON, staff, DAY, total, total);
    }

    private double n(Object o) {
        return ((Number) o).doubleValue();
    }

    @Test
    void theViewsSplitSalesAndBookingsByTheOnePredicate() {
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, appointment_date, start_time, end_time, status, price) "
                + "VALUES (?, ?, 8210, ?, TIME '11:00', TIME '12:00', 'COMPLETED', 30), (?, ?, 8210, ?, TIME '12:00', TIME '13:00', 'COMPLETED', 20)",
                SALON, renterStaff, DAY, SALON, ownStaff, DAY);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total),0) FROM salon_sales WHERE business_id = ?", Double.class, SALON)).isEqualTo(100.0);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total),0) FROM renter_sales WHERE business_id = ?", Double.class, SALON)).isEqualTo(40.0);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(price),0) FROM salon_appointments WHERE business_id = ?", Double.class, SALON)).isEqualTo(20.0);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(price),0) FROM renter_appointments WHERE business_id = ?", Double.class, SALON)).isEqualTo(30.0);
        // before the rental started, the same staff member's sale is the salon's
        jdbc.update("INSERT INTO sales (business_id, staff_id, sale_date, sale_time, subtotal, total, status, payment_method) "
                + "VALUES (?, ?, ?, TIME '10:00', 7, 7, 'COMPLETED', 'CASH')", SALON, renterStaff, DAY.minusDays(60));
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total),0) FROM salon_sales WHERE business_id = ?", Double.class, SALON)).isEqualTo(107.0);
    }

    @SuppressWarnings("unchecked")
    @Test
    void ledgerDashboardAndPnlLeaveTheRenterOutAndShowItSeparately() {
        Map<String, Object> totals = (Map<String, Object>) ledger.ledger(SALON, DAY, DAY, null, null, null, null).get("totals");
        assertThat(n(totals.get("takings"))).isEqualTo(100.0);
        assertThat(n(totals.get("renterRevenue"))).isEqualTo(40.0);

        Map<String, Object> d = dashboard.getDashboard(SALON, DAY, DAY, "Asia/Baku");
        assertThat(n(((Map<String, Object>) d.get("kpis")).get("revenue") instanceof Map<?, ?> m ? m.get("value") : 0)).isEqualTo(100.0);
        assertThat(n(d.get("renterRevenue"))).isEqualTo(40.0);

        Map<String, Object> pl = expenses.profitAndLoss(SALON, DAY, DAY);
        assertThat(n(pl.get("revenue"))).isEqualTo(100.0);
        assertThat(n(pl.get("renterRevenue"))).isEqualTo(40.0);
    }

    @Test
    void aStoppedRentalKeepsItsPastAsRenterRevenue() {
        jdbc.update("UPDATE chair_rentals SET active = FALSE, ended_on = ? WHERE staff_id = ?", DAY.plusDays(1), renterStaff);
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total),0) FROM renter_sales WHERE business_id = ?", Double.class, SALON)).isEqualTo(40.0);
        sale(renterStaff, 5);   // same day, still inside the rental
        jdbc.update("INSERT INTO sales (business_id, staff_id, sale_date, sale_time, subtotal, total, status, payment_method) "
                + "VALUES (?, ?, ?, TIME '10:00', 9, 9, 'COMPLETED', 'CASH')", SALON, renterStaff, DAY.plusDays(5));
        assertThat(jdbc.queryForObject("SELECT COALESCE(SUM(total),0) FROM salon_sales WHERE business_id = ? AND staff_id = ?", Double.class, SALON, renterStaff)).isEqualTo(9.0);
    }
}
