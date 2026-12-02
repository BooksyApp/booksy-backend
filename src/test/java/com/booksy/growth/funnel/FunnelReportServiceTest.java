package com.booksy.growth.funnel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import java.util.List;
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

/** V431 + the report: client steps from funnel_events, server steps from their own tables, Baku days. */
@Testcontainers(disabledWithoutDocker = true)
class FunnelReportServiceTest {

    @Container
    @SuppressWarnings("resource")
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    static JdbcTemplate jdbc;
    static FunnelReportService reports;
    static final LocalDate D1 = LocalDate.of(2026, 12, 1);
    static final LocalDate D2 = LocalDate.of(2026, 12, 2);

    @BeforeAll
    static void seed() {
        Flyway.configure().dataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword())
                .locations("classpath:db/migration").load().migrate();
        jdbc = new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword()));
        reports = new FunnelReportService(jdbc);

        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        // Baku is UTC+4: 2026-12-01 10:00 UTC is Dec 1 in Baku, 2026-12-01 21:00 UTC is already Dec 2.
        insertEvent("app_open", "ios_business", a, "instagram", "2026-12-01 10:00");
        insertEvent("app_open", "ios_business", a, "instagram", "2026-12-01 10:05");
        insertEvent("app_open", "android_business", b, null, "2026-12-01 21:00");
        insertEvent("welcome_register_tap", "ios_business", a, "instagram", "2026-12-01 10:06");
        insertEvent("app_open", "ios_business", UUID.randomUUID().toString(), null, "2026-11-20 10:00"); // out of range

        long owner = user("owner@example.test", "BUSINESS_OWNER", false, "2026-12-01 10:10");
        user("tester@example.test", "BUSINESS_OWNER", true, "2026-12-01 10:10");
        user("customer@example.test", "CUSTOMER", false, "2026-12-01 10:10");
        jdbc.update("INSERT INTO email_otp_codes (email, user_id, purpose, code_hash, expires_at, created_at, consumed_at) "
                + "VALUES ('owner@example.test', ?, 'SIGNUP_VERIFY', 'h', now(), '2026-12-01 10:11', '2026-12-01 10:12'), "
                + "('owner@example.test', ?, 'SIGNUP_VERIFY', 'h', now(), '2026-12-01 10:13', NULL)", owner, owner);
        long biz = jdbc.queryForObject("INSERT INTO businesses (name, owner_id, created_at, approval_status, approved_at, "
                + "approved_by) VALUES ('S', ?, '2026-12-01 21:00', 'APPROVED', '2026-12-01 22:00', 'ops@getbooqi.tech') "
                + "RETURNING id", Long.class, owner);
        // A grandfathered salon is not a fresh approval.
        jdbc.update("INSERT INTO businesses (name, created_at, approval_status, approved_at, approved_by) "
                + "VALUES ('Old', '2026-01-01', 'APPROVED', '2026-12-01 10:00', 'grandfathered (V430)')");
        jdbc.update("INSERT INTO appointments (business_id, status, booking_source, created_at, "
                + "appointment_date, start_time, end_time) VALUES "
                + "(?, 'CONFIRMED', 'hub', '2026-12-01 23:00', '2026-12-05', '10:00', '11:00'), "
                + "(?, 'CONFIRMED', 'web', '2026-12-02 08:00', '2026-12-05', '11:00', '12:00'), "
                + "(?, 'CONFIRMED', 'web', '2026-12-02 09:00', '2026-12-05', '12:00', '13:00')", biz, biz, biz);
    }

    static void insertEvent(String event, String app, String anon, String source, String at) {
        jdbc.update("INSERT INTO funnel_events (event, app, anon_id, source, created_at) VALUES (?, ?, ?::uuid, ?, ?::timestamp)",
                event, app, anon, source, at);
    }

    static long user(String email, String role, boolean test, String at) {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, role, is_test, created_at) "
                + "VALUES (?, 'x', ?, ?, ?::timestamp) RETURNING id", Long.class, email, role, test, at);
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> step(Map<String, Object> report, String key) {
        return ((List<Map<String, Object>>) report.get("steps")).stream()
                .filter(s -> key.equals(s.get("key"))).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    static long dayValue(Map<String, Object> report, LocalDate day, String key) {
        return ((List<Map<String, Object>>) report.get("daily")).stream()
                .filter(d -> day.toString().equals(d.get("date"))).map(d -> ((Map<String, Long>) d.get("steps")).get(key))
                .findFirst().orElseThrow();
    }

    @Test
    void countsClientAndServerStepsPerBakuDay() {
        Map<String, Object> r = reports.report(D1, D2, null, null);

        assertThat(step(r, "app_open")).containsEntry("count", 3L).containsEntry("unique", 2L);
        assertThat(dayValue(r, D1, "app_open")).isEqualTo(1L);
        assertThat(dayValue(r, D2, "app_open")).isEqualTo(1L);

        assertThat(step(r, "signup_created")).containsEntry("unique", 1L); // test account and customer left out
        assertThat(step(r, "email_code_sent")).containsEntry("count", 2L).containsEntry("unique", 1L);
        assertThat(step(r, "email_verified")).containsEntry("unique", 1L);
        assertThat(step(r, "business_created")).containsEntry("unique", 1L);
        assertThat(dayValue(r, D2, "business_created")).isEqualTo(1L);
        assertThat(step(r, "application_approved")).containsEntry("unique", 1L); // grandfathered one ignored
        assertThat(step(r, "first_booking_received")).containsEntry("unique", 1L); // hub entry is not "received"
        assertThat(dayValue(r, D2, "first_booking_received")).isEqualTo(1L);

        // welcome_register_tap (1 anon) after welcome_shown (0) is compared to app_open (2).
        assertThat(step(r, "welcome_register_tap")).containsEntry("conversionPct", 50.0).containsEntry("dropOffPct", 50.0);
        assertThat(step(r, "landing_view")).containsEntry("conversionPct", null);
        assertThat((List<String>) r.get("sources")).containsExactly("instagram");
    }

    @Test
    void appAndSourceFiltersNarrowTheClientSteps() {
        assertThat(step(reports.report(D1, D2, "android_business", null), "app_open")).containsEntry("unique", 1L);
        assertThat(step(reports.report(D1, D2, null, "instagram"), "app_open")).containsEntry("count", 2L);
    }

    @Test
    void badRangesAndAppsAreRefused() {
        assertThatThrownBy(() -> reports.report(D2, D1, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reports.report(D1.minusDays(400), D1, null, null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> reports.report(D1, D2, "ios_customer", null)).isInstanceOf(IllegalArgumentException.class);
    }
}
