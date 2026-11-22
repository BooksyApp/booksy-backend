package com.booksy.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.booking.controller.CustomerPaymentController;
import com.booksy.messaging.repository.MessagingRepository;
import com.booksy.notification.service.CustomerNotificationPrefs;

/** A customer sees only their own payments/receipts; per-type switches default on and persist. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, properties = {
        "spring.cache.type=none",
        "spring.autoconfigure.exclude=org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"})
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class CustomerPaymentsAndPrefsTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    @DynamicPropertySource
    static void datasource(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        r.add("spring.datasource.username", POSTGRES::getUsername);
        r.add("spring.datasource.password", POSTGRES::getPassword);
        r.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        r.add("spring.flyway.enabled", () -> "true");
        r.add("spring.jpa.hibernate.ddl-auto", () -> "validate");
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired CustomerPaymentController payments;
    @Autowired CustomerNotificationPrefs prefs;
    @Autowired MessagingRepository messaging;

    @Test
    @SuppressWarnings("unchecked")
    void paymentsAndReceiptsAreOwnOnly() {
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (1, 'Biz', 'ACTIVE') ON CONFLICT (id) DO NOTHING");
        jdbc.update("INSERT INTO sales (business_id, client_email, total, subtotal, status) VALUES (1, 'a@x.az', 30, 30, 'COMPLETED')");
        jdbc.update("INSERT INTO sales (business_id, client_email, total, subtotal, status) VALUES (1, 'b@x.az', 50, 50, 'COMPLETED')");
        var a = new UsernamePasswordAuthenticationToken("a@x.az", "n", List.of());
        var b = new UsernamePasswordAuthenticationToken("b@x.az", "n", List.of());
        List<Map<String, Object>> items = (List<Map<String, Object>>) payments.list(a, 0).get("items");
        assertThat(items).hasSize(1);
        String mine = (String) items.get(0).get("id");
        assertThat(payments.receipt(a, mine).getBody()).contains("Biz");
        assertThatThrownBy(() -> payments.receipt(b, mine)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void prefsDefaultOnAndPersistPerType() {
        assertThat(prefs.allows("c@x.az", "BOOKING_REMINDER", "email")).isTrue();
        prefs.put("C@x.az", Map.of("BOOKING_REMINDER", Map.of("email", false, "bogus", false)));
        assertThat(prefs.allows("c@x.az", "BOOKING_REMINDER", "email")).isFalse();
        assertThat(prefs.allows("c@x.az", "BOOKING_REMINDER", "push")).isTrue();
        assertThat(prefs.allows("d@x.az", "BOOKING_REMINDER", "email")).isTrue();
        assertThat(prefs.get("c@x.az").get("BOOKING_REMINDER").get("email")).isFalse();
    }

    @Test
    void unreadTotalIsZeroForACustomerWithoutThreads() {
        assertThat(messaging.customerUnreadTotal(987654L)).isZero();
    }
}
