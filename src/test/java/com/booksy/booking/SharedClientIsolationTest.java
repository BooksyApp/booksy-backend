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
}
