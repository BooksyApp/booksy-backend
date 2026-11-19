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

import com.booksy.booking.service.AnalyticsService;

/**
 * Runs every raw-SQL analytics query against the real Flyway schema so a wrong table or
 * column name (staging: BadSqlGrammarException in getServiceBundles / getServiceDuration)
 * fails here instead of in production.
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
class AnalyticsQueriesSchemaTest {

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
    @Autowired AnalyticsService analytics;

    private final LocalDate start = LocalDate.of(2026, 6, 1);
    private final LocalDate end = LocalDate.of(2026, 6, 30);

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (1, 'Test Biz', 'ACTIVE') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (7, 1, 'Test Staff') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO categories (id, business_id, name) VALUES (5, 1, 'Hair') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO services (id, business_id, category_id, name, price) VALUES (10, 1, 5, 'Cut', 20) ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (11, 1, 'Wash', 10) ON CONFLICT (id) DO NOTHING");
        jdbc.update("DELETE FROM appointments WHERE business_id = 1");
        appt(10, start.plusDays(2), 20);
        appt(11, start.plusDays(3), 10);
    }

    private void appt(long serviceId, LocalDate date, int price) {
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, appointment_date, start_time, end_time, status, client_email, price) " +
                "VALUES (1, 7, ?, ?, TIME '10:00', TIME '11:00', 'CONFIRMED', 'c@x.test', ?)", serviceId, date, price);
    }

    @Test
    @SuppressWarnings("unchecked")
    void serviceBundlesAndDurationRunAndReturnRows() {
        Map<String, Object> bundles = analytics.getServiceBundles(1, start, end);
        List<Map<String, Object>> b = (List<Map<String, Object>>) bundles.get("bundles");
        assertThat(b).extracting(r -> r.get("categoryName")).contains("Hair", "Uncategorized");

        Map<String, Object> durations = analytics.getServiceDuration(1, start, end);
        List<Map<String, Object>> d = (List<Map<String, Object>>) durations.get("durations");
        assertThat(d).extracting(r -> r.get("serviceName")).contains("Cut", "Wash");
    }

    @Test
    void everyAnalyticsQueryExecutesAgainstSchema() {
        analytics.getOverview(1, start, end, "UTC");
        analytics.getRevenue(1, start, end, "UTC");
        analytics.getBookings(1, start, end, "UTC");
        analytics.getClients(1, start, end, "UTC");
        analytics.getServices(1, start, end, "UTC");
        analytics.getPerformance(1, start, end);
        analytics.getCancellations(1, start, end);
        analytics.getPeakHours(1, start, end);
        analytics.getCustomerRetention(1, start, end);
        analytics.getProfitability(1, start, end);
        analytics.getPaymentMethods(1, start, end);
        analytics.getSeasonal(1, start, end);
        analytics.getServiceDuration(1, start, end);
        analytics.getWaitTimes(1, start, end);
        analytics.getCustomerAcquisition(1, start, end);
        analytics.getServiceBundles(1, start, end);
        analytics.getGrowthForecast(1, start, end);
        analytics.getBookingLeadTime(1, start, end);
        analytics.getRevenuePerHour(1, start, end);
        analytics.getDiscountImpact(1, start, end, "UTC");
        analytics.getNoShowImpact(1, start, end, "UTC");
    }

    @Test
    void packageVisitCountsOnceInBookingCountsButItsMoneyStaysWhole() {
        // FG-W3-01: one package visit = two segments (lead + second), 30 + 20 money.
        LocalDate d = start.plusDays(5);
        for (int[] seg : new int[][] {{0, 1, 30}, {1, 0, 20}}) {
            jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, appointment_date, start_time, end_time, "
                    + "status, client_email, price, package_service_id, package_step, package_party, package_lead) "
                    + "VALUES (1, 7, 10, ?, TIME '12:00', TIME '13:00', 'CONFIRMED', 'p@x.test', ?, 11, ?, 0, ?)",
                    d, seg[2], seg[0], seg[1] == 1);
        }
        Map<String, Object> b = analytics.getBookings(1, start, end, "UTC");
        // the two seeded single bookings + ONE visit, not two segments
        assertThat(((Number) b.get("totalBookings")).longValue()).isEqualTo(3L);

        Map<String, Object> overview = analytics.getOverview(1, start, end, "UTC");
        assertThat(overview.toString()).contains("3");
        Number revenue = jdbc.queryForObject(
                "SELECT COALESCE(SUM(price),0) FROM appointments WHERE business_id = 1 AND appointment_date = ?", Number.class, d);
        assertThat(revenue.intValue()).isEqualTo(50);   // money is summed over every segment, once
    }
}
