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

/**
 * HUB-V3: the payments ledger reads one salon only, and its statuses and totals add up:
 * a split tender, a partial refund and a sale left partly on account.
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
class SalesLedgerTenantTest {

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

    static final LocalDate DAY = LocalDate.of(2026, 6, 10);

    @BeforeEach
    void seed() {
        for (int b : new int[] {801, 802}) {
            jdbc.update("DELETE FROM sales WHERE business_id = ?", b);
            jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon " + b + "', 'ACTIVE') ON CONFLICT (id) DO NOTHING", b);
        }
        jdbc.update("INSERT INTO clients (id, business_id, first_name, email, status) VALUES (8010, 801, 'Ann', 'ann-ledger@x.test', 'ACTIVE') ON CONFLICT (id) DO NOTHING");

        long split = sale(801, 100, "SPLIT");
        tender(split, "CASH", 40);
        tender(split, "CARD_TERMINAL", 60);

        long refunded = sale(801, 50, "CARD_TERMINAL");
        tender(refunded, "CARD_TERMINAL", 50);
        jdbc.update("INSERT INTO sale_refunds (business_id, sale_id, amount, method, reason) VALUES (801, ?, 20, 'CARD_TERMINAL', 'test')", refunded);

        long onAccount = sale(801, 80, "CASH");
        tender(onAccount, "CASH", 30);
        jdbc.update("INSERT INTO client_balance_entries (business_id, client_id, kind, amount, sale_id) VALUES (801, 8010, 'DEBT', 50, ?)", onAccount);

        long other = sale(802, 999, "CASH");
        tender(other, "CASH", 999);
    }

    private long sale(int b, double total, String method) {
        return jdbc.queryForObject("INSERT INTO sales (business_id, sale_date, sale_time, subtotal, total, status, payment_method, client_name) "
                + "VALUES (?, ?, TIME '10:00', ?, ?, 'COMPLETED', ?, 'Ann') RETURNING id", Long.class, b, DAY, total, total, method);
    }

    private void tender(long saleId, String method, double amount) {
        jdbc.update("INSERT INTO sale_payments (sale_id, method, amount) VALUES (?, ?, ?)", saleId, method, amount);
    }

    @SuppressWarnings("unchecked")
    @Test
    void salonOneSeesOnlyItsOwnPaymentsAndTheyAddUp() {
        Map<String, Object> out = ledger.ledger(801, DAY, DAY, null, null, null, null);
        List<Map<String, Object>> rows = (List<Map<String, Object>>) out.get("rows");
        assertThat(rows).hasSize(3);
        assertThat(rows).extracting(r -> r.get("status")).containsExactlyInAnyOrder("PAID", "PART_REFUNDED", "PARTIAL");

        Map<String, Object> totals = (Map<String, Object>) out.get("totals");
        assertThat(((Number) totals.get("takings")).doubleValue()).isEqualTo(180.0);
        assertThat(((Number) totals.get("refunds")).doubleValue()).isEqualTo(20.0);
        assertThat(((Number) totals.get("net")).doubleValue()).isEqualTo(160.0);
        assertThat(((Number) totals.get("owed")).doubleValue()).isEqualTo(50.0);
        Map<String, Object> byMethod = (Map<String, Object>) totals.get("byMethod");
        assertThat(((Number) byMethod.get("CASH")).doubleValue()).isEqualTo(70.0);
        assertThat(((Number) byMethod.get("CARD_TERMINAL")).doubleValue()).isEqualTo(110.0);
    }

    @SuppressWarnings("unchecked")
    @Test
    void filtersByMethodAndStatusAndNeverLeaksAnotherSalon() {
        List<Map<String, Object>> owed = (List<Map<String, Object>>) ledger.ledger(801, DAY, DAY, "DEBT", null, null, null).get("rows");
        assertThat(owed).hasSize(1);
        List<Map<String, Object>> refunded = (List<Map<String, Object>>) ledger.ledger(801, DAY, DAY, null, null, "PART_REFUNDED", null).get("rows");
        assertThat(refunded).hasSize(1);

        Map<String, Object> other = ledger.ledger(802, DAY, DAY, null, null, null, null);
        assertThat((List<Map<String, Object>>) other.get("rows")).hasSize(1);
        assertThat(((Number) ((Map<String, Object>) other.get("totals")).get("takings")).doubleValue()).isEqualTo(999.0);
    }
}
