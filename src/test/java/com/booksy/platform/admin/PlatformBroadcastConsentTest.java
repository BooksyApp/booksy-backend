package com.booksy.platform.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Broadcast audiences must honour the latest marketing consent decision. */
@Testcontainers(disabledWithoutDocker = true)
class PlatformBroadcastConsentTest {

    @Container
    static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("postgres:16-alpine");

    JdbcTemplate jdbc;
    PlatformBroadcastService service;

    @BeforeEach
    void setUp() {
        jdbc = new JdbcTemplate(new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword()));
        jdbc.execute("DROP TABLE IF EXISTS consent_log, appointments, businesses, users, promo_codes");
        jdbc.execute("CREATE TABLE users (id BIGSERIAL PRIMARY KEY, email VARCHAR(255), role VARCHAR(30), is_active BOOLEAN)");
        jdbc.execute("CREATE TABLE businesses (id BIGSERIAL PRIMARY KEY, owner_id BIGINT, suspended_at TIMESTAMP, country_code VARCHAR(2))");
        jdbc.execute("CREATE TABLE appointments (id BIGSERIAL PRIMARY KEY, business_id BIGINT, client_email VARCHAR(255), appointment_date DATE, booking_source VARCHAR(20))");
        jdbc.execute("CREATE TABLE promo_codes (id BIGSERIAL PRIMARY KEY, business_id BIGINT, code VARCHAR(40), active BOOLEAN)");
        jdbc.execute("CREATE TABLE consent_log (id BIGSERIAL PRIMARY KEY, user_id BIGINT, email VARCHAR(255), business_id BIGINT, "
                + "consent_type VARCHAR(40) NOT NULL, granted BOOLEAN NOT NULL, created_at TIMESTAMP NOT NULL DEFAULT now())");
        service = new PlatformBroadcastService(jdbc, null, null, null);
    }

    private void customer(String email) {
        jdbc.update("INSERT INTO users (email, role, is_active) VALUES (?, 'CUSTOMER', TRUE)", email);
    }

    private void consent(String email, String type, boolean granted, String at) {
        jdbc.update("INSERT INTO consent_log (email, consent_type, granted, created_at) VALUES (?, ?, ?, ?::timestamp)",
                email, type, granted, at);
    }

    private void booked(String email, String source) {
        jdbc.update("INSERT INTO appointments (business_id, client_email, appointment_date, booking_source) "
                + "VALUES (1, ?, CURRENT_DATE, ?)", email, source);
    }

    @Test
    void salonBroughtCustomersNeverGetBooqiMarketing() {
        // R02 G4: only the salon's own channels -> excluded; one booqi booking -> included.
        for (String e : List.of("link@x.test", "mixed@x.test", "legacy@x.test", "fresh@x.test", "noconsent@x.test",
                "admin@x.test", "api@x.test")) {
            customer(e);
            consent(e, "marketing_email", !e.startsWith("noconsent"), "2026-01-01");
        }
        booked("link@x.test", "web_link");
        booked("link@x.test", "qr");
        booked("link@x.test", "hub");
        booked("mixed@x.test", "qr");
        booked("mixed@x.test", "web_marketplace");
        booked("legacy@x.test", null);
        booked("noconsent@x.test", "web_marketplace");
        booked("admin@x.test", "admin"); // made for the salon by booqi's admin: the salon's client
        booked("admin@x.test", "hub");
        booked("api@x.test", "api"); // booqi's own app: stays

        assertThat(service.recipients("customers", null))
                .containsExactlyInAnyOrder("mixed@x.test", "legacy@x.test", "fresh@x.test", "api@x.test");
        assertThat(service.recipients("customers-active", null))
                .containsExactlyInAnyOrder("mixed@x.test", "legacy@x.test", "api@x.test");
    }

    @Test
    void aBroadcastCannotCarryOneSalonsOffer() {
        jdbc.update("INSERT INTO promo_codes (business_id, code, active) VALUES (1, 'GLAM20', TRUE), (1, 'OLD10', FALSE)");
        assertThat(service.salonSpecific("Book at https://getbooqi.tech/salon/glam_123 today")).startsWith("salon link");
        assertThat(service.salonSpecific("Use code glam20 for 20% off")).isEqualTo("promo code GLAM20");
        assertThat(service.salonSpecific("Use OLD10")).isNull();
        assertThat(service.salonSpecific("New on booqi: book any salon in Baku at https://getbooqi.tech/search")).isNull();
    }

    @Test
    void onlyLatestOptInIsIncluded() {
        customer("in@x.test");
        customer("out@x.test");
        customer("none@x.test");
        consent("IN@x.test", "marketing_email", true, "2026-01-01");
        consent("out@x.test", "marketing_email", true, "2026-01-01");
        consent("out@x.test", "marketing_email", false, "2026-02-01");

        List<String> got = service.recipients("customers", null);
        assertThat(got).containsExactly("in@x.test");
    }

    @Test
    void optOutThenOptInIsIncluded() {
        customer("back@x.test");
        consent("back@x.test", "marketing_email", false, "2026-01-01");
        consent("back@x.test", "marketing_email", true, "2026-03-01");
        assertThat(service.recipients("customers", null)).containsExactly("back@x.test");
    }

    @Test
    void stalledOwnersSkipOwnerTipsOptOutButKeepNoRecord() {
        jdbc.update("INSERT INTO users (email, role, is_active) VALUES ('o1@x.test','BUSINESS_OWNER',TRUE),('o2@x.test','BUSINESS_OWNER',TRUE)");
        jdbc.update("INSERT INTO businesses (owner_id) SELECT id FROM users");
        consent("o2@x.test", "owner_tips", true, "2026-01-01");
        consent("o2@x.test", "owner_tips", false, "2026-02-01");
        assertThat(service.recipients("salon-owners-stalled", null)).containsExactly("o1@x.test");
    }
}
