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
        jdbc.execute("DROP TABLE IF EXISTS consent_log, appointments, businesses, users");
        jdbc.execute("CREATE TABLE users (id BIGSERIAL PRIMARY KEY, email VARCHAR(255), role VARCHAR(30), is_active BOOLEAN)");
        jdbc.execute("CREATE TABLE businesses (id BIGSERIAL PRIMARY KEY, owner_id BIGINT, suspended_at TIMESTAMP, country_code VARCHAR(2))");
        jdbc.execute("CREATE TABLE appointments (id BIGSERIAL PRIMARY KEY, business_id BIGINT, client_email VARCHAR(255), appointment_date DATE)");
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
