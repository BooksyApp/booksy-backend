package com.booksy.payment.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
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


/**
 * HUB-V3: the tax summary reads one salon only — two salons with invoices in the same month,
 * each sees its own tax.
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
class TaxSummaryTenantTest {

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
    @Autowired IssuedInvoiceService invoices;

    static final LocalDate DAY = LocalDate.of(2026, 6, 15);

    @BeforeEach
    void seed() {
        for (int b : new int[] {701, 702}) {
            jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Salon " + b + "', 'ACTIVE') ON CONFLICT (id) DO NOTHING", b);
            jdbc.update("DELETE FROM invoices WHERE business_id = ?", b);
            jdbc.update("DELETE FROM expenses WHERE business_id = ?", b);
            jdbc.update("DELETE FROM sales WHERE business_id = ?", b);
            int k = b == 701 ? 1 : 10;
            jdbc.update("INSERT INTO sales (business_id, sale_date, subtotal, total, status) VALUES (?, ?, ?, ?, 'COMPLETED')", b, DAY, 300 * k, 300 * k);
            jdbc.update("INSERT INTO expenses (business_id, category, amount, spent_on) VALUES (?, 'RENT', ?, ?)", b, 100 * k, DAY);
            jdbc.update("INSERT INTO invoices (business_id, number, issued_on, net_amount, tax_amount, gross_amount, tax_rate) "
                    + "VALUES (?, ?, ?, ?, ?, ?, 18)", b, "INV-" + b, DAY, 100 * k, 18 * k, 118 * k);
        }
    }

    @SuppressWarnings("unchecked")
    @Test
    void taxSummaryIsPerSalon() {
        Map<String, Object> one = invoices.taxSummary(701, DAY.withDayOfMonth(1), DAY.plusDays(5));
        Map<String, Object> totals = (Map<String, Object>) one.get("totals");
        assertThat(((Number) totals.get("count")).longValue()).isEqualTo(1);
        assertThat(new BigDecimal(String.valueOf(totals.get("tax")))).isEqualByComparingTo("18");
        List<Map<String, Object>> byRate = (List<Map<String, Object>>) one.get("byRate");
        assertThat(byRate).hasSize(1);

        Map<String, Object> two = invoices.taxSummary(702, DAY.withDayOfMonth(1), DAY.plusDays(5));
        assertThat(new BigDecimal(String.valueOf(((Map<String, Object>) two.get("totals")).get("tax")))).isEqualByComparingTo("180");
    }
}
