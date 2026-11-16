package com.booksy.business.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.business.api.SalonSlugs;

/**
 * business.getbooqi.tech: V143 backfills businesses.public_id for salons that existed before
 * it, and the panel resolver answers only the salon's owner and active team (404 for others).
 */
@Testcontainers(disabledWithoutDocker = true)
class PanelSalonResolverTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static JdbcTemplate jdbc;
    static long owner;
    static long otherOwner;
    static long stylist;
    static long salon;
    static long otherSalon;

    private static Flyway flyway(String target) {
        return Flyway.configure()
                .dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").table("flyway_schema_history")
                .target(target).load();
    }

    @BeforeAll
    static void schema() {
        flyway("142").migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        owner = user("owner@x.test");
        otherOwner = user("other@x.test");
        stylist = user("stylist@x.test");
        // Salons created before V143: the migration must give each its own public_id.
        salon = jdbc.queryForObject("INSERT INTO businesses (name, status, owner_id) VALUES ('Bakı Saç Studiyası', 'ACTIVE', ?) RETURNING id",
                Long.class, owner);
        otherSalon = jdbc.queryForObject("INSERT INTO businesses (name, status, owner_id) VALUES ('Other', 'ACTIVE', ?) RETURNING id",
                Long.class, otherOwner);
        jdbc.update("INSERT INTO staff (business_id, name, user_id, is_active) VALUES (?, 'Stylist', ?, TRUE)", salon, stylist);
        flyway("latest").migrate();
    }

    private static long user(String email) {
        return jdbc.queryForObject("INSERT INTO users (email, role, is_active) VALUES (?, 'BUSINESS_OWNER', TRUE) RETURNING id",
                Long.class, email);
    }

    private static UUID publicId(long businessId) {
        return jdbc.queryForObject("SELECT public_id FROM businesses WHERE id = ?", UUID.class, businessId);
    }

    @Test
    void existingSalonsAreBackfilledWithDistinctIdsAndNewOnesGetOne() {
        assertThat(publicId(salon)).isNotNull().isNotEqualTo(publicId(otherSalon));
        long fresh = jdbc.queryForObject("INSERT INTO businesses (name, status) VALUES ('New', 'ACTIVE') RETURNING id", Long.class);
        assertThat(publicId(fresh)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT is_nullable FROM information_schema.columns "
                + "WHERE table_name = 'businesses' AND column_name = 'public_id'", String.class)).isEqualTo("NO");
    }

    @Test
    void ownerAndTeamResolveTheirSalonByUuidWhateverTheSlug() {
        var resolver = new PanelSalonResolver(jdbc);
        String key = SalonSlugs.panelKey("Bakı Saç Studiyası", publicId(salon));
        assertThat(key).isEqualTo("baki-sac-studiyasi_" + publicId(salon));

        Map<String, Object> r = resolver.resolve(owner, key).orElseThrow();
        assertThat(r).containsEntry("id", salon).containsEntry("panelKey", key).containsEntry("canonical", true);
        assertThat(resolver.resolve(stylist, key)).isPresent();
        // A stale or missing name part still finds it, flagged for a redirect to the canonical key.
        Map<String, Object> stale = resolver.resolve(owner, "old-name_" + publicId(salon)).orElseThrow();
        assertThat(stale).containsEntry("canonical", false).containsEntry("panelKey", key);
        assertThat(resolver.resolve(owner, publicId(salon).toString())).isPresent();
    }

    @Test
    void anyoneElseGetsNothing() {
        var resolver = new PanelSalonResolver(jdbc);
        String key = SalonSlugs.panelKey("Bakı Saç Studiyası", publicId(salon));
        assertThat(resolver.resolve(otherOwner, key)).isEmpty();
        assertThat(resolver.resolve(otherOwner, "x_" + UUID.randomUUID())).isEmpty();
        assertThat(resolver.resolve(owner, "baki_" + salon)).isEmpty();
        assertThat(resolver.resolve(owner, "garbage")).isEmpty();
        jdbc.update("UPDATE staff SET is_active = FALSE WHERE user_id = ?", stylist);
        try {
            assertThat(resolver.resolve(stylist, key)).isEmpty();
        } finally {
            jdbc.update("UPDATE staff SET is_active = TRUE WHERE user_id = ?", stylist);
        }
    }
}
