package com.booksy.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.booking.service.ClientFieldService;
import com.booksy.booking.service.ClientTagService;

/**
 * FG-W2-05: custom client fields and the tag / field client filter, scoped to one salon.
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
class ClientFieldFilterTest {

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
    @Autowired ClientFieldService fields;
    @Autowired ClientTagService tags;

    private static final long OWNER = 9501L;
    private static final long SALON = 9502L;
    private static final long OTHER_SALON = 9503L;
    private static final long C1 = 9511L;
    private static final long C2 = 9512L;
    private static final long C_OTHER = 9513L;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, 'f-9501@test.invalid', 'x') ON CONFLICT (id) DO NOTHING", OWNER);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'F1', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", SALON, OWNER);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'F2', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", OTHER_SALON, OWNER);
        jdbc.update("INSERT INTO clients (id, business_id, first_name) VALUES (?, ?, 'Ayla') ON CONFLICT (id) DO NOTHING", C1, SALON);
        jdbc.update("INSERT INTO clients (id, business_id, first_name) VALUES (?, ?, 'Nigar') ON CONFLICT (id) DO NOTHING", C2, SALON);
        jdbc.update("INSERT INTO clients (id, business_id, first_name) VALUES (?, ?, 'Other') ON CONFLICT (id) DO NOTHING", C_OTHER, OTHER_SALON);
        jdbc.update("DELETE FROM client_field_defs WHERE business_id IN (?, ?)", SALON, OTHER_SALON);
        jdbc.update("DELETE FROM client_tags WHERE business_id IN (?, ?)", SALON, OTHER_SALON);
    }

    private UUID publicId(long clientId) {
        return jdbc.queryForObject("SELECT public_id FROM clients WHERE id = ?", UUID.class, clientId);
    }

    @Test
    void valuesAreValidatedByType() {
        String num = fields.createField(SALON, "Shoe size", "NUMBER", null).get("id").toString();
        String sel = fields.createField(SALON, "Hair type", "select", List.of("Dry", "Oily")).get("id").toString();
        assertThatThrownBy(() -> fields.setClientFields(SALON, C1, Map.of(num, "abc"))).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> fields.setClientFields(SALON, C1, Map.of(sel, "Curly"))).isInstanceOf(ResponseStatusException.class);
        fields.setClientFields(SALON, C1, Map.of(num, "38,5", sel, "Dry"));
        assertThat(fields.clientFields(SALON, C1)).extracting(m -> m.get("value")).containsExactly("38.5", "Dry");
    }

    @Test
    void filterCombinesTagAndFieldAndStaysInOneSalon() {
        String f = fields.createField(SALON, "Allergy", "TEXT", null).get("id").toString();
        String tag = tags.createTag(SALON, "VIP", "#112233").get("id").toString();
        fields.setClientFields(SALON, C1, Map.of(f, "Latex"));
        fields.setClientFields(SALON, C2, Map.of(f, "Nuts"));
        tags.setTags(SALON, C1, List.of(tag));

        assertThat(fields.filterClients(SALON, tag, null, null)).containsExactly(publicId(C1));
        assertThat(fields.filterClients(SALON, null, f, "nut")).containsExactly(publicId(C2));
        assertThat(fields.filterClients(SALON, tag, f, "nut")).isEmpty();
        assertThat(fields.filterClients(SALON, null, f, null)).containsExactlyInAnyOrder(publicId(C1), publicId(C2));
        // another salon never sees this salon's field or tag
        assertThatThrownBy(() -> fields.filterClients(OTHER_SALON, null, f, null)).isInstanceOf(ResponseStatusException.class);
        assertThat(fields.filterClients(OTHER_SALON, tag, null, null)).isEmpty();
    }

    @Test
    void aTagCanBeRenamedAndRecoloured() {
        String tag = tags.createTag(SALON, "Regular", "#112233").get("id").toString();
        long internal = jdbc.queryForObject("SELECT id FROM client_tags WHERE public_id = ?::uuid", Long.class, tag);
        assertThat(tags.updateTag(SALON, internal, "Loyal", "#ABCDEF")).containsEntry("name", "Loyal").containsEntry("colour", "#ABCDEF");
        assertThatThrownBy(() -> tags.updateTag(OTHER_SALON, internal, "X", "#ABCDEF")).isInstanceOf(ResponseStatusException.class);
    }
}
