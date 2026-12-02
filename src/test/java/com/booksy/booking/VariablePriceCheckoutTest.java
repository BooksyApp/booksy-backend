package com.booksy.booking;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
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

import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingAppointmentService;
import com.booksy.booking.service.PaymentConfirmationService;

/**
 * FROM / RANGE prices end to end: a visit is booked at the minimum, the salon types the final
 * price at the till, and the sale, the commission base and the revenue reports (which sum
 * appointments.price) all carry the final price — not the minimum. A FIXED service keeps its
 * catalogue price whatever the till sends (#56).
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
class VariablePriceCheckoutTest {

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

    static final long SALON = 7431;

    @Autowired JdbcTemplate jdbc;
    @Autowired PaymentConfirmationService confirmation;
    @Autowired BookingAppointmentService appointments;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO businesses (id, name, status, currency) VALUES (?, 'Range Salon', 'ACTIVE', 'AZN') "
                + "ON CONFLICT (id) DO NOTHING", SALON);
    }

    private long service(String type, String price, String max) {
        return jdbc.queryForObject("INSERT INTO services (business_id, name, duration, price, price_type, price_max) "
                + "VALUES (?, ?, 60, ?::numeric, ?, ?::numeric) RETURNING id", Long.class,
                SALON, type + "-" + System.nanoTime(), price, type, max);
    }

    private long appointment(long serviceId, String price) {
        return jdbc.queryForObject("INSERT INTO appointments (business_id, service_id, appointment_date, start_time, "
                + "end_time, status, price, client_name) VALUES (?, ?, CURRENT_DATE - 1, TIME '00:00', TIME '00:30', "
                + "'CONFIRMED', ?::numeric, 'Test') RETURNING id", Long.class, SALON, serviceId, price);
    }

    private String publicId(long appt) {
        return jdbc.queryForObject("SELECT public_id::text FROM appointments WHERE id = ?", String.class, appt);
    }

    private Map<String, Object> checkout(long appt, long serviceId, String unitPrice) {
        Map<String, Object> body = new HashMap<>();
        body.put("businessId", (int) SALON);
        body.put("paymentMethod", "CASH");
        body.put("appointmentId", publicId(appt));
        Map<String, Object> item = new HashMap<>();
        item.put("serviceId", (int) serviceId);
        item.put("quantity", 1);
        item.put("unitPrice", new BigDecimal(unitPrice));
        item.put("appointmentId", publicId(appt));
        body.put("items", new ArrayList<>(List.of(item)));
        return confirmation.confirmPayment(body, "k-range-" + System.nanoTime());
    }

    private BigDecimal saleTotal(Object saleId) {
        return jdbc.queryForObject("SELECT total FROM sales WHERE id = ?", BigDecimal.class, ((Number) saleId).longValue());
    }

    private BigDecimal appointmentPrice(long appt) {
        return jdbc.queryForObject("SELECT price FROM appointments WHERE id = ?", BigDecimal.class, appt);
    }

    private Appointment read(long appt) {
        return appointments.listByBusiness(SALON, null, null, 500, 0).stream()
                .filter(a -> a.getId() == appt).findFirst().orElseThrow();
    }

    @Test
    void rangeVisitIsShownAsARangeUntilPaidThenTheTillPriceIsTheSaleAndTheReportedRevenue() {
        long svc = service("RANGE", "30", "50");
        long appt = appointment(svc, "30");

        Appointment before = read(appt);
        assertThat(before.getPriceType()).isEqualTo("RANGE");
        assertThat(before.getPriceMax()).isEqualByComparingTo("50");
        assertThat(before.getPrice()).isEqualByComparingTo("30");

        Map<String, Object> out = checkout(appt, svc, "45");

        assertThat(saleTotal(out.get("saleId"))).isEqualByComparingTo("45");
        // Revenue, staff targets and client spend all sum appointments.price.
        assertThat(appointmentPrice(appt)).isEqualByComparingTo("45");
        Appointment after = read(appt);
        assertThat(after.getPriceType()).isEqualTo("FIXED");
        assertThat(after.getPriceMax()).isNull();
    }

    @Test
    void fromVisitSoldBelowItsMinimumIsAllowedAndRecorded() {
        long svc = service("FROM", "30", null);
        long appt = appointment(svc, "30");
        Map<String, Object> out = checkout(appt, svc, "25");
        assertThat(saleTotal(out.get("saleId"))).isEqualByComparingTo("25");
        assertThat(appointmentPrice(appt)).isEqualByComparingTo("25");
    }

    @Test
    void fixedVisitKeepsTheCatalogPriceWhateverTheTillSends() {
        long svc = service("FIXED", "30", null);
        long appt = appointment(svc, "30");
        Map<String, Object> out = checkout(appt, svc, "0");
        assertThat(saleTotal(out.get("saleId"))).isEqualByComparingTo("30");
        assertThat(appointmentPrice(appt)).isEqualByComparingTo("30");
    }
}
