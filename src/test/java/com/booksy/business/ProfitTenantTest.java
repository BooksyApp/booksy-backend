package com.booksy.business;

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

import com.booksy.business.records.ExpenseService;

/**
 * HUB-V3: the monthly profit and expense edits read and write one salon only — two salons with
 * sales and expenses in the same month, each sees and changes only its own.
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
class ProfitTenantTest {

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
    void monthlyProfitIsPerSalon() {
        Map<String, Object> one = expenses.monthly(701, LocalDate.of(2026, 6, 30), 3);
        List<Map<String, Object>> months = (List<Map<String, Object>>) one.get("months");
        assertThat(months).hasSize(3);
        Map<String, Object> june = months.get(2);
        assertThat(june.get("month")).isEqualTo("2026-06");
        assertThat((BigDecimal) june.get("revenue")).isEqualByComparingTo("300");
        assertThat((BigDecimal) june.get("expenses")).isEqualByComparingTo("100");
        assertThat((BigDecimal) june.get("profit")).isEqualByComparingTo("200");

        Map<String, Object> two = expenses.monthly(702, LocalDate.of(2026, 6, 30), 3);
        assertThat((BigDecimal) ((Map<String, Object>) two.get("totals")).get("profit")).isEqualByComparingTo("2000");
    }

    @Test
    void anotherSalonCannotEditTheExpense() {
        Long id = jdbc.queryForObject("SELECT id FROM expenses WHERE business_id = 701 LIMIT 1", Long.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> expenses.update(702, id, Map.of("amount", 1)))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        Map<String, Object> mine = expenses.update(701, id, Map.of("amount", 150, "description", "Chair rent"));
        assertThat(new BigDecimal(String.valueOf(mine.get("amount")))).isEqualByComparingTo("150");
        assertThat(mine.get("description")).isEqualTo("Chair rent");
    }
}
