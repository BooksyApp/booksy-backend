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

import com.booksy.booking.service.AnalyticsDashboardService;

/**
 * HUB-V3: every query behind the Reports dashboard reads one salon only. Two salons get the
 * same kind of data; salon 1's dashboard must count salon 1's and nothing of salon 2's —
 * money, visits, channels, clients, rebooking, occupancy, heatmap and cohorts.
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
class AnalyticsDashboardTenantTest {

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
    @Autowired AnalyticsDashboardService dashboard;

    static final LocalDate START = LocalDate.of(2026, 6, 1);
    static final LocalDate END = LocalDate.of(2026, 6, 30);

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM sales WHERE business_id IN (901, 902)");
        jdbc.update("DELETE FROM appointments WHERE business_id IN (901, 902)");
        for (int b : new int[] {901, 902}) {
            int staff = b * 10;
            jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon " + b + "', 'ACTIVE') ON CONFLICT (id) DO NOTHING", b);
            jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (?, ?, ?) ON CONFLICT (id) DO NOTHING", staff, b, "Staff " + b);
            jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (?, ?, 'Cut', 50) ON CONFLICT (id) DO NOTHING", staff, b);
            jdbc.update("INSERT INTO staff_working_hours (staff_id, day_of_week, start_time, end_time) VALUES (?, 'MONDAY', '09:00', '17:00') "
                    + "ON CONFLICT (staff_id, day_of_week) DO NOTHING", staff);
        }
        // Salon 1: one returning client who rebooked, one new client from the marketplace.
        appt(901, "ann@x.test", START.minusMonths(1), "COMPLETED", "hub", START.minusMonths(1));
        appt(901, "ann@x.test", START.plusDays(1), "COMPLETED", "hub", START.minusDays(3));
        appt(901, "ann@x.test", START.plusDays(20), "CONFIRMED", "hub", START.plusDays(2));
        appt(901, "bob@x.test", START.plusDays(5), "COMPLETED", "web_marketplace", START.plusDays(4));
        sale(901, START.plusDays(1), 60);
        sale(901, START.plusDays(5), 40);
        // Salon 2: more of everything, which must not leak into salon 1's figures.
        for (int i = 0; i < 5; i++) {
            appt(902, "c" + i + "@y.test", START.plusDays(i), "COMPLETED", "widget", START.minusDays(1));
            sale(902, START.plusDays(i), 1000);
        }
    }

    private void appt(int b, String email, LocalDate day, String status, String source, LocalDate created) {
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, service_name, price, appointment_date, start_time, end_time, "
                + "status, client_email, booking_source, created_at) VALUES (?, ?, ?, 'Cut', 50, ?, TIME '10:00', TIME '11:00', ?, ?, ?, ?)",
                b, b * 10, b * 10, day, status, email, source, created.atStartOfDay());
    }

    private void sale(int b, LocalDate day, double total) {
        jdbc.update("INSERT INTO sales (business_id, sale_date, subtotal, total, status) VALUES (?, ?, ?, ?, 'COMPLETED')", b, day, total, total);
    }

    @SuppressWarnings("unchecked")
    private static double kpi(Map<String, Object> d, String k) {
        return ((Number) ((Map<String, Object>) ((Map<String, Object>) d.get("kpis")).get(k)).get("value")).doubleValue();
    }

    @Test
    @SuppressWarnings("unchecked")
    void salonOneSeesOnlyItsOwnData() {
        Map<String, Object> d = dashboard.getDashboard(901, START, END, "UTC");

        assertThat(kpi(d, "revenue")).isEqualTo(100.0);
        assertThat(kpi(d, "averageTicket")).isEqualTo(50.0);
        assertThat(kpi(d, "bookings")).isEqualTo(3.0);
        assertThat(kpi(d, "clients")).isEqualTo(2.0);
        assertThat(kpi(d, "returningClients")).isEqualTo(1.0);
        assertThat(kpi(d, "newClients")).isEqualTo(1.0);
        // Ann's June 2 visit was followed by a booking made the next day; Bob's was not.
        assertThat(kpi(d, "rebookingRate")).isEqualTo(50.0);
        // One marketplace visit of three.
        assertThat(kpi(d, "onlineShare")).isEqualTo(33.3);

        List<Map<String, Object>> sources = (List<Map<String, Object>>) d.get("sources");
        assertThat(sources).anySatisfy(s -> {
            assertThat(s.get("source")).isEqualTo("widget");
            assertThat(((Number) s.get("bookings")).longValue()).isZero();
        });

        List<Map<String, Object>> staff = (List<Map<String, Object>>) d.get("staff");
        assertThat(staff).extracting(s -> s.get("name")).containsExactly("Staff 901");

        long heat = ((List<Map<String, Object>>) d.get("heatmap")).stream()
                .mapToLong(r -> ((Number) r.get("bookings")).longValue()).sum();
        assertThat(heat).isEqualTo(3);

        double trend = ((List<Map<String, Object>>) d.get("revenueTrend")).stream()
                .mapToDouble(r -> ((Number) r.get("revenue")).doubleValue()).sum();
        assertThat(trend).isEqualTo(100.0);

        long cohortClients = ((List<Map<String, Object>>) d.get("cohorts")).stream()
                .mapToLong(r -> ((Number) r.get("clients")).longValue()).sum();
        assertThat(cohortClients).isEqualTo(2);
    }

    @Test
    void expectedRevenueCountsBookedUnpaidOnly() {
        // Three live bookings of 50 and no payment on any of them: collected 100 comes from sales.
        assertThat(kpi(dashboard.getDashboard(901, START, END, "UTC"), "expectedRevenue")).isEqualTo(150.0);
        jdbc.update("UPDATE appointments SET payment_status = 'PAID' WHERE business_id = 901 AND appointment_date = ?", START.plusDays(1));
        assertThat(kpi(dashboard.getDashboard(901, START, END, "UTC"), "expectedRevenue")).isEqualTo(100.0);
        assertThat(kpi(dashboard.getDashboard(901, START, END, "UTC"), "revenue")).isEqualTo(100.0);
    }

    @Test
    void salonTwoDoesNotSeeSalonOne() {
        Map<String, Object> d = dashboard.getDashboard(902, START, END, "UTC");
        assertThat(kpi(d, "revenue")).isEqualTo(5000.0);
        assertThat(kpi(d, "bookings")).isEqualTo(5.0);
        assertThat(kpi(d, "clients")).isEqualTo(5.0);
        assertThat(kpi(d, "returningClients")).isZero();
        assertThat(kpi(d, "onlineShare")).isEqualTo(100.0);
    }
}
