package com.booksy.payment;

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

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #176: updating a commission rule with {@code staffId: null} explicitly present must
 * clear staff_id (staff-specific rule -> global), while omitting the key leaves it.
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
class CommissionRuleUpdateTest {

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
    @Autowired CommissionController controller;

    private Long newRuleWithStaff(long staffId) {
        return jdbc.queryForObject(
                "INSERT INTO commission_rules (business_id, staff_id, category, type, value, is_active) " +
                "VALUES (1, ?, 'DEFAULT', 'PERCENTAGE', 10, true) RETURNING id", Long.class, staffId);
    }

    @Test
    void explicitNullStaffIdClearsTheColumn() {
        Long id = newRuleWithStaff(7);
        Map<String, Object> body = new HashMap<>();
        body.put("staffId", null);          // key present, value null

        controller.updateRule(id, body);

        assertThat(jdbc.queryForObject("SELECT staff_id FROM commission_rules WHERE id = ?", Long.class, id))
                .isNull();
    }

    @Test
    void omittingStaffIdLeavesItUnchanged() {
        Long id = newRuleWithStaff(7);

        controller.updateRule(id, Map.of("value", 15));   // staffId key absent

        assertThat(jdbc.queryForObject("SELECT staff_id FROM commission_rules WHERE id = ?", Long.class, id))
                .isEqualTo(7L);
    }
}
