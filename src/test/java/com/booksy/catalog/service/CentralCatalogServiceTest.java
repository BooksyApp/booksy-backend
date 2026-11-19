package com.booksy.catalog.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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

import com.booksy.catalog.dto.CentralPushRequest;

/**
 * FG-W5-10: the central push creates and updates only the owner's own salons, keeps a local
 * price override unless the price is locked, and never reaches another owner's salon.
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
class CentralCatalogServiceTest {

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
    @Autowired CentralCatalogService central;

    private static final long OWNER_A = 9601L;
    private static final long OWNER_B = 9602L;
    private static final long SRC = 9611L;     // owner A, the source
    private static final long DST = 9612L;     // owner A, a target
    private static final long OTHER = 9613L;   // owner B
    private static final long SVC = 9621L;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, 'ca-" + OWNER_A + "@test.invalid', 'x') ON CONFLICT (id) DO NOTHING", OWNER_A);
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, 'cb-" + OWNER_B + "@test.invalid', 'x') ON CONFLICT (id) DO NOTHING", OWNER_B);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'Src', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", SRC, OWNER_A);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'Dst', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", DST, OWNER_A);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'Other', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", OTHER, OWNER_B);
        jdbc.update("DELETE FROM services WHERE business_id IN (?, ?, ?)", SRC, DST, OTHER);
        jdbc.update("INSERT INTO services (id, business_id, name, duration, price) VALUES (?, ?, 'Haircut', 30, 50)", SVC, SRC);
    }

    private UUID publicId(String table, long id) {
        return jdbc.queryForObject("SELECT public_id FROM " + table + " WHERE id = ?", UUID.class, id);
    }

    private CentralPushRequest push(boolean lock) {
        return new CentralPushRequest(List.of(publicId("services", SVC)),
                List.of(publicId("businesses", DST), publicId("businesses", OTHER)), lock);
    }

    @Test
    void theOtherOwnersSalonIsNeverATarget() {
        List<Map<String, Object>> rows = central.preview(OWNER_A, SRC, push(false));
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0)).containsEntry("targetBusinessId", DST).containsEntry("action", "CREATE");
    }

    @Test
    void applyCreatesTheServiceInTheOwnersOtherSalonOnly() {
        central.apply(OWNER_A, SRC, push(false));

        Integer inDst = jdbc.queryForObject("SELECT COUNT(*) FROM services WHERE business_id = ? AND name = 'Haircut'", Integer.class, DST);
        Integer inOther = jdbc.queryForObject("SELECT COUNT(*) FROM services WHERE business_id = ?", Integer.class, OTHER);
        assertThat(inDst).isEqualTo(1);
        assertThat(inOther).isZero();
    }

    @Test
    void aLocalPriceOverrideSurvivesAPushUnlessThePriceIsLocked() {
        central.apply(OWNER_A, SRC, push(false));
        jdbc.update("UPDATE services SET price = 70 WHERE business_id = ?", DST);   // branch overrides
        jdbc.update("UPDATE services SET price = 60 WHERE id = ?", SVC);            // owner changes central price

        central.apply(OWNER_A, SRC, push(false));
        assertThat(priceIn(DST)).isEqualByComparingTo(new BigDecimal("70"));

        central.apply(OWNER_A, SRC, push(true));
        assertThat(priceIn(DST)).isEqualByComparingTo(new BigDecimal("60"));
        Boolean locked = jdbc.queryForObject("SELECT central_price_locked FROM services WHERE business_id = ?", Boolean.class, DST);
        assertThat(locked).isTrue();
    }

    private CentralPushRequest pushWithOverride(boolean lock, String price) {
        return new CentralPushRequest(List.of(publicId("services", SVC)),
                List.of(publicId("businesses", DST), publicId("businesses", OTHER)), lock,
                List.of(new CentralPushRequest.PriceOverride(publicId("services", SVC), publicId("businesses", DST), new BigDecimal(price))));
    }

    @Test
    void thePushCanSetAnotherPriceForOneSalonAndLaterPushesKeepIt() {
        central.apply(OWNER_A, SRC, pushWithOverride(false, "65"));
        assertThat(priceIn(DST)).isEqualByComparingTo(new BigDecimal("65"));
        assertThat(jdbc.queryForObject("SELECT price FROM services WHERE id = ?", BigDecimal.class, SVC)).isEqualByComparingTo(new BigDecimal("50"));

        jdbc.update("UPDATE services SET price = 55 WHERE id = ?", SVC);   // owner changes the central price
        central.apply(OWNER_A, SRC, push(false));
        assertThat(priceIn(DST)).isEqualByComparingTo(new BigDecimal("65"));   // the salon's own price stays
    }

    @Test
    void aLockedPushTakesNoPerSalonPriceAndTheOtherOwnersSalonStaysOut() {
        assertThatThrownBy(() -> central.preview(OWNER_A, SRC, pushWithOverride(true, "65")))
                .hasMessageContaining("locked");
        assertThatThrownBy(() -> central.preview(OWNER_A, SRC, pushWithOverride(false, "-1")))
                .hasMessageContaining("Invalid");
        central.apply(OWNER_A, SRC, pushWithOverride(false, "65"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM services WHERE business_id = ?", Integer.class, OTHER)).isZero();
    }

    private BigDecimal priceIn(long businessId) {
        return jdbc.queryForObject("SELECT price FROM services WHERE business_id = ?", BigDecimal.class, businessId);
    }

    @Test
    void aForeignSourceSalonIsRefused() {
        assertThatThrownBy(() -> central.preview(OWNER_B, SRC, push(false))).hasMessageContaining("Salon not found");
    }
}
