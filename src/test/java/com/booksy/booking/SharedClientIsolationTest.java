package com.booksy.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

import com.booksy.booking.service.SharedClientService;

/**
 * FG-W5-08 isolation: clients are shared only between salons of one owner, only when that
 * owner has switched sharing on, and never with another owner's salon.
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
class SharedClientIsolationTest {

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
    @Autowired SharedClientService shared;

    private static final long OWNER_A = 9101L;
    private static final long OWNER_B = 9102L;
    private static final long SALON_A1 = 9201L;   // owner A, the one working
    private static final long SALON_A2 = 9202L;   // owner A, holds the client
    private static final long SALON_B1 = 9301L;   // owner B
    private static final long CLIENT_A2 = 9401L;

    @BeforeEach
    void seed() {
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, 'a-" + OWNER_A + "@test.invalid', 'x') ON CONFLICT (id) DO NOTHING", OWNER_A);
        jdbc.update("INSERT INTO users (id, email, password_hash) VALUES (?, 'b-" + OWNER_B + "@test.invalid', 'x') ON CONFLICT (id) DO NOTHING", OWNER_B);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'A1', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", SALON_A1, OWNER_A);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'A2', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", SALON_A2, OWNER_A);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'B1', 'ACTIVE', ?) ON CONFLICT (id) DO NOTHING", SALON_B1, OWNER_B);
        jdbc.update("INSERT INTO clients (id, business_id, first_name, last_name, phone, notes) VALUES (?, ?, 'Leyla', 'Hasanova', '+994500000001', 'allergic to latex') ON CONFLICT (id) DO NOTHING",
                CLIENT_A2, SALON_A2);
        // Rows other tests of this class leave behind (visits, extra clients, adopted copies).
        jdbc.update("DELETE FROM appointments WHERE client_id IN (SELECT id FROM clients WHERE id IN (9401, 9402, 9403) OR shared_from_client_id IN (9401, 9402, 9403))");
        jdbc.update("DELETE FROM clients WHERE id IN (9402, 9403) OR shared_from_client_id IN (9401, 9402, 9403)");
        jdbc.update("DELETE FROM owner_client_sharing WHERE owner_id IN (?, ?)", OWNER_A, OWNER_B);
    }

    @Test
    void sharingIsOffByDefaultSoNothingIsVisible() {
        assertThat(shared.search(SALON_A1, "")).isEmpty();
    }

    @Test
    void anOwnersOtherSalonSeesTheClientOnceSharingIsOn() {
        shared.setSharing(OWNER_A, true);

        assertThat(shared.search(SALON_A1, "leyla"))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row).containsEntry("salonId", SALON_A2);
                    assertThat(row).containsEntry("notes", "allergic to latex");
                    assertThat(row).containsEntry("alreadyAdded", false);
                });
    }

    @Test
    void theSalonThatHoldsTheClientDoesNotSeeItAsAShare() {
        shared.setSharing(OWNER_A, true);
        assertThat(shared.search(SALON_A2, "")).isEmpty();
    }

    @Test
    void anotherOwnersSalonNeverSeesTheClient_evenWithSharingOn() {
        shared.setSharing(OWNER_A, true);
        shared.setSharing(OWNER_B, true);

        assertThat(shared.search(SALON_B1, "")).isEmpty();
        assertThatThrownBy(() -> shared.adopt(SALON_B1, CLIENT_A2)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void adoptingCopiesTheClientOnceAndIsRefusedWhenSharingIsOff() {
        assertThatThrownBy(() -> shared.adopt(SALON_A1, CLIENT_A2)).isInstanceOf(ResponseStatusException.class);

        shared.setSharing(OWNER_A, true);
        long local = shared.adopt(SALON_A1, CLIENT_A2);
        assertThat(shared.adopt(SALON_A1, CLIENT_A2)).isEqualTo(local);
        assertThat(shared.search(SALON_A1, "leyla")).singleElement()
                .satisfies(row -> assertThat(row).containsEntry("alreadyAdded", true));
    }

    @Test
    void oneListAcrossTheOwnersSalons_includesTheWorkingSalonOnlyOnRequest() {
        shared.setSharing(OWNER_A, true);
        jdbc.update("INSERT INTO clients (id, business_id, first_name, phone) VALUES (9402, ?, 'Own', '+994500000002') ON CONFLICT (id) DO NOTHING", SALON_A1);

        assertThat(shared.search(SALON_A1, "", false)).extracting(r -> r.get("firstName")).doesNotContain("Own");
        assertThat(shared.search(SALON_A1, "", true)).extracting(r -> r.get("firstName")).contains("Own", "Leyla");
        // Never another owner's clients, even with the flag.
        assertThat(shared.search(SALON_B1, "", true)).extracting(r -> r.get("firstName")).doesNotContain("Own", "Leyla");
    }

    @Test
    void aClientsHistoryShowsVisitsFromAllTheOwnersSalonsOnlyWhenSharing() {
        jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (9501, ?, 'S1') ON CONFLICT (id) DO NOTHING", SALON_A1);
        jdbc.update("INSERT INTO staff (id, business_id, name) VALUES (9502, ?, 'S2') ON CONFLICT (id) DO NOTHING", SALON_A2);
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (9601, ?, 'Cut', 10) ON CONFLICT (id) DO NOTHING", SALON_A1);
        jdbc.update("INSERT INTO services (id, business_id, name, price) VALUES (9602, ?, 'Color', 20) ON CONFLICT (id) DO NOTHING", SALON_A2);
        jdbc.update("DELETE FROM appointments WHERE client_id IN (9401, 9403)");
        jdbc.update("INSERT INTO clients (id, business_id, first_name, phone) VALUES (9403, ?, 'Leyla', '+994 50 000 00 01') ON CONFLICT (id) DO NOTHING", SALON_A1);
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, client_id, appointment_date, start_time, end_time, status, price) "
                + "VALUES (?, 9501, 9601, 9403, '2026-01-10', '10:00', '11:00', 'COMPLETED', 10)", SALON_A1);
        jdbc.update("INSERT INTO appointments (business_id, staff_id, service_id, client_id, appointment_date, start_time, end_time, status, price) "
                + "VALUES (?, 9502, 9602, 9401, '2026-02-10', '10:00', '11:00', 'COMPLETED', 20)", SALON_A2);

        // Sharing off: only this salon's own visit.
        assertThat(shared.ownerVisits(SALON_A1, 9403)).extracting(r -> r.get("salon_name")).containsExactly("A1");

        shared.setSharing(OWNER_A, true);
        assertThat(shared.ownerVisits(SALON_A1, 9403)).extracting(r -> r.get("salon_name")).containsExactly("A2", "A1");
        // The client must belong to the salon named: another salon's id returns nothing.
        assertThat(shared.ownerVisits(SALON_B1, 9403)).isEmpty();
    }
}
