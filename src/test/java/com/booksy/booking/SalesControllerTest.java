package com.booksy.booking;

import com.booksy.booking.controller.SalesController;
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

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** #144: sale items are batch-inserted; #142: getSaleById reads them back without a swallow-and-retry. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude=" +
                        "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration," +
                        "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class SalesControllerTest {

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

    @Autowired SalesController sales;
    @Autowired JdbcTemplate jdbc;

    @Test
    @SuppressWarnings("unchecked")
    void createSalePersistsItemsAndGetReadsThemBack() {
        Map<String, Object> body = Map.of(
                "businessId", 1,
                "clientName", "Casey",
                "subtotal", "50.00",
                "total", "50.00",
                "paymentMethod", "CASH",
                "items", List.of(
                        Map.of("serviceName", "Cut", "unitPrice", "30.00", "quantity", 1),
                        Map.of("serviceName", "Wash", "unitPrice", "20.00", "quantity", 1)));

        Map<String, Object> created = sales.createSale(body, null);
        Long saleId = ((Number) created.get("id")).longValue();

        Integer itemCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM sale_items WHERE sale_id = ?", Integer.class, saleId);
        assertThat(itemCount).isEqualTo(2);

        Map<String, Object> fetched = sales.getSaleById(saleId);
        assertThat((List<Map<String, Object>>) fetched.get("items")).hasSize(2);
    }

    @Test
    void getSaleByIdMissingIsNotFound() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> sales.getSaleById(999_999L))
                .hasMessageContaining("404");
    }
}
