package com.booksy.approvalflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.booksy.auth.service.PasswordResetService;
import com.booksy.business.service.SalonDiscoveryService;
import com.booksy.growth.assisted.AssistedSalonService;
import com.booksy.growth.funnel.FunnelReportService;
import com.booksy.platform.approval.SalonApprovalState;

/** Assisted onboarding end to end: create, claim by link, expired, revoked, resend, duplicate, throttle, funnel. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class AssistedSalonFlowTest {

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

    private static final String DOMAIN = "@assist-test.example";

    @Autowired JdbcTemplate jdbc;
    @Autowired PasswordEncoder encoder;
    @Autowired AssistedSalonService assisted;
    @Autowired PasswordResetService passwordReset;
    @Autowired SalonDiscoveryService discovery;
    @Autowired SalonApprovalState approval;
    @Autowired FunnelReportService funnel;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM notification_log WHERE recipient_email LIKE ?", "%" + DOMAIN);
        jdbc.update("DELETE FROM staff WHERE business_id IN (SELECT id FROM businesses WHERE owner_id IN (SELECT id FROM users WHERE email LIKE ?))", "%" + DOMAIN);
        jdbc.update("DELETE FROM businesses WHERE owner_id IN (SELECT id FROM users WHERE email LIKE ?)", "%" + DOMAIN);
        jdbc.update("UPDATE users SET business_id = NULL WHERE email LIKE ?", "%" + DOMAIN);
        jdbc.update("DELETE FROM users WHERE email LIKE ?", "%" + DOMAIN);
        approval.evict();
    }

    private AssistedSalonService.CreateRequest req(String email) {
        return new AssistedSalonService.CreateRequest("Leyla Gözəllik", "Leyla Məmmədova", email, "+994501234567",
                "Nəsimi", "Nizami küç. 10", "gozellik", null, null);
    }

    private Map<String, Object> create(String email) {
        return assisted.create(req(email), "ops@booqi.az", null);
    }

    private long bid(Map<String, Object> item) {
        return jdbc.queryForObject("SELECT business_id FROM assisted_salons WHERE owner_email = ?", Long.class,
                ((String) item.get("ownerEmail")));
    }

    /** The raw token is never stored; the mail's link carries it. */
    private String tokenFromMail(String email) {
        String body = jdbc.queryForObject("SELECT body FROM notification_log WHERE recipient_email = ? AND type = 'ASSISTED_SALON_INVITE' "
                + "ORDER BY id DESC LIMIT 1", String.class, email);
        int i = body.indexOf("/claim?token=");
        assertThat(i).as("claim link in the mail").isPositive();
        String rest = body.substring(i + "/claim?token=".length());
        int end = 0;
        while (end < rest.length() && (Character.isLetterOrDigit(rest.charAt(end)) || rest.charAt(end) == '-' || rest.charAt(end) == '_')) end++;
        return rest.substring(0, end);
    }

    private int mails(String email) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification_log WHERE recipient_email = ? AND type = 'ASSISTED_SALON_INVITE'",
                Integer.class, email);
    }

    @Test
    void createBuildsAFinishedSalonAndInvitesTheOwner() {
        String email = "leyla" + DOMAIN;
        Map<String, Object> item = create(email);
        long biz = bid(item);

        assertThat(item.get("status")).isEqualTo("invited");
        assertThat(item.get("serviceCount")).isEqualTo(7L);
        assertThat(item.get("publicPath").toString()).startsWith("/salon/leyla-gozellik_");
        assertThat(jdbc.queryForObject("SELECT approval_status FROM businesses WHERE id = ?", String.class, biz)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT approved_by FROM businesses WHERE id = ?", String.class, biz)).isEqualTo("assisted:ops@booqi.az");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_hours WHERE business_id = ? AND is_enabled", Integer.class, biz)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM service_staff_assignments a JOIN services s ON s.id = a.service_id WHERE s.business_id = ?",
                Integer.class, biz)).isEqualTo(7);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE business_id = ? AND role = 'OWNER' AND user_id IS NOT NULL", Integer.class, biz)).isEqualTo(1);

        Map<String, Object> user = jdbc.queryForMap("SELECT role, email_verified, business_id, is_active FROM users WHERE email = ?", email);
        assertThat(user.get("role")).isEqualTo("BUSINESS_OWNER");
        assertThat(user.get("email_verified")).isEqualTo(false);
        assertThat(((Number) user.get("business_id")).longValue()).isEqualTo(biz);

        // Visible to customers (the page is finished) but closed to booking until the owner claims it.
        approval.evict();
        assertThat(discovery.listed(biz)).isTrue();
        assertThat(jdbc.queryForObject("SELECT online_booking_enabled FROM businesses WHERE id = ?", Boolean.class, biz)).isFalse();

        // Az-language mail with a one-click link, token stored hashed only.
        assertThat(mails(email)).isEqualTo(1);
        String subject = jdbc.queryForObject("SELECT subject FROM notification_log WHERE recipient_email = ? AND type = 'ASSISTED_SALON_INVITE'", String.class, email);
        assertThat(subject).contains("salonunuz hazırdır");
        String token = tokenFromMail(email);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assisted_salons WHERE token_hash = ?", Integer.class, token)).isZero();
        assertThat(jdbc.queryForObject("SELECT token_hash FROM assisted_salons WHERE business_id = ?", String.class, biz)).hasSize(64);
        assertThat(item.get("inviteQueued")).isEqualTo(true);

        // Who created it is in the audit log.
        assertThat(jdbc.queryForObject("SELECT summary FROM audit_log WHERE business_id = ? AND entity_type = 'ASSISTED_SALON' ORDER BY id LIMIT 1",
                String.class, biz)).contains("ops@booqi.az");
    }

    @Test
    void customServicesReplaceThePackAndAreValidated() {
        var svc = new AssistedSalonService.ServiceInput("Test xidmət", 30, new BigDecimal("15"), "FIXED", null, null);
        var r = new AssistedSalonService.CreateRequest("Custom Salon", "Aysel Əliyeva", "custom" + DOMAIN, null, null, null, null, List.of(svc), null);
        Map<String, Object> item = assisted.create(r, "ops@booqi.az", null);
        assertThat(item.get("serviceCount")).isEqualTo(1L);

        var bad = new AssistedSalonService.ServiceInput("Pis", 2, new BigDecimal("15"), "FIXED", null, null);
        assertThatThrownBy(() -> assisted.create(new AssistedSalonService.CreateRequest("X", "Y Z", "bad" + DOMAIN, null, null, null, null, List.of(bad), null), "a", null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("müddəti");
        assertThatThrownBy(() -> assisted.create(new AssistedSalonService.CreateRequest("X", "Y Z", "bad" + DOMAIN, null, null, null, "nope", null, null), "a", null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("tanınmadı");
        assertThatThrownBy(() -> assisted.create(new AssistedSalonService.CreateRequest("X", "Y Z", "not-an-email", null, null, null, "spa", null, null), "a", null))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("e-poçtu");
    }

    @Test
    void anEmailAloneCreatesASalonWithADerivedNameAndDefaultHours() {
        String email = "leyla.mammadova" + DOMAIN;
        Map<String, Object> item = assisted.create(new AssistedSalonService.CreateRequest(null, null, email, null, null, null, null, null, null),
                "ops@booqi.az", null);
        long biz = bid(item);
        assertThat(item.get("salonName")).isEqualTo("Salon Leyla Mammadova");
        assertThat(item.get("ownerName")).isEqualTo("Leyla Mammadova");
        assertThat(item.get("needsName")).isEqualTo(true);
        assertThat(item.get("serviceCount")).isEqualTo(0L);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM business_hours WHERE business_id = ? AND is_enabled AND start_time = '10:00' AND end_time = '19:00'",
                Integer.class, biz)).isEqualTo(6);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE business_id = ? AND user_id IS NOT NULL", Integer.class, biz)).isEqualTo(1);

        // The mail greets by the email's name, does not present the placeholder as the salon, and asks for the real name.
        String body = jdbc.queryForObject("SELECT body FROM notification_log WHERE recipient_email = ? AND type = 'ASSISTED_SALON_INVITE'", String.class, email);
        assertThat(body).contains("Salam, Leyla!").contains("real adını").doesNotContain("Salon Leyla Mammadova ·");

        // Once the owner renames the salon the flag clears.
        jdbc.update("UPDATE businesses SET name = 'Leyla Beauty' WHERE id = ?", biz);
        assertThat(assisted.item(biz).get("needsName")).isEqualTo(false);
        // A real name given up front is never flagged.
        Map<String, Object> named = assisted.create(new AssistedSalonService.CreateRequest("Real Salon", null, "named" + DOMAIN, null, null, null, null, null, null),
                "ops@booqi.az", null);
        assertThat(named.get("needsName")).isEqualTo(false);
        assertThat(named.get("salonName")).isEqualTo("Real Salon");
    }

    @Test
    void bulkCreateReportsEachRowAndKeepsGoingPastFailures() {
        jdbc.update("INSERT INTO users (email, password_hash, role, email_verified, is_active) VALUES (?, ?, 'CUSTOMER', TRUE, TRUE)",
                "have" + DOMAIN, encoder.encode("secret-pass-1"));
        java.util.Set<String> seen = new java.util.HashSet<>();
        List<String> in = List.of("one" + DOMAIN, "have" + DOMAIN, "not-an-email", "ONE" + DOMAIN, "two" + DOMAIN);
        List<Map<String, Object>> out = in.stream().map(e -> assisted.bulkRow(e, null, "ops@booqi.az", null, seen)).toList();
        assertThat(out).extracting(r -> r.get("status")).containsExactly("created", "exists", "invalid", "exists", "created");
        assertThat(out.get(0).get("id")).isNotNull();
        assertThat(out.get(1).get("message").toString()).contains("artıq booqi hesabı var");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assisted_salons WHERE owner_email IN (?, ?)", Integer.class, "one" + DOMAIN, "two" + DOMAIN)).isEqualTo(2);
        assertThat(mails("one" + DOMAIN)).isEqualTo(1);
    }

    @Test
    void claimingBySettingAPasswordVerifiesTheEmailAndOpensBooking() {
        String email = "claim" + DOMAIN;
        long biz = bid(create(email));
        String token = tokenFromMail(email);

        assertThat(assisted.preview(token)).containsEntry("salonName", "Leyla Gözəllik").containsEntry("email", email);

        passwordReset.reset(token, "yeni-sifre-1");

        Map<String, Object> user = jdbc.queryForMap("SELECT email_verified, password_hash FROM users WHERE email = ?", email);
        assertThat(user.get("email_verified")).isEqualTo(true);
        assertThat(encoder.matches("yeni-sifre-1", (String) user.get("password_hash"))).isTrue();
        assertThat(assisted.item(biz).get("status")).isEqualTo("claimed");
        assertThat(assisted.item(biz).get("claimedAt")).isNotNull();
        assertThat(jdbc.queryForObject("SELECT online_booking_enabled FROM businesses WHERE id = ?", Boolean.class, biz)).isTrue();

        // Single use: the same link is dead now, and a resend is refused.
        assertThatThrownBy(() -> passwordReset.reset(token, "baska-sifre-2")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> assisted.preview(token)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("vaxtı");
        assertThatThrownBy(() -> assisted.resend(biz, "ops@booqi.az", null)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("artıq");
        assertThatThrownBy(() -> assisted.revoke(biz, "ops@booqi.az", null)).isInstanceOf(ResponseStatusException.class);
    }

    @Test
    void anExpiredLinkIsDeadAndShowsAsExpired() {
        String email = "late" + DOMAIN;
        long biz = bid(create(email));
        String token = tokenFromMail(email);
        Timestamp past = Timestamp.valueOf(LocalDateTime.now().minusMinutes(1));
        jdbc.update("UPDATE assisted_salons SET token_expires_at = ? WHERE business_id = ?", past, biz);
        jdbc.update("UPDATE password_reset_tokens SET expires_at = ? WHERE user_id = (SELECT owner_user_id FROM assisted_salons WHERE business_id = ?)", past, biz);

        assertThat(assisted.item(biz).get("status")).isEqualTo("expired");
        assertThatThrownBy(() -> passwordReset.reset(token, "yeni-sifre-1")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> assisted.preview(token)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("vaxtı");
        assertThat(assisted.list("expired", null, 0, 20).get("total")).isEqualTo(1L);

        // A resend gives a fresh link that works (after the cool-down).
        jdbc.update("UPDATE assisted_salons SET invite_sent_at = ? WHERE business_id = ?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5)), biz);
        assisted.resend(biz, "ops@booqi.az", null);
        assertThat(assisted.item(biz).get("status")).isEqualTo("invited");
        String fresh = tokenFromMail(email);
        assertThat(fresh).isNotEqualTo(token);
        passwordReset.reset(fresh, "yeni-sifre-1");
        assertThat(assisted.item(biz).get("status")).isEqualTo("claimed");
    }

    @Test
    void revokingKillsTheLinkAndTheForgotPasswordDoorAndResendRestoresIt() {
        String email = "revoke" + DOMAIN;
        long biz = bid(create(email));
        String token = tokenFromMail(email);

        Map<String, Object> revoked = assisted.revoke(biz, "ops@booqi.az", null);
        assertThat(revoked.get("status")).isEqualTo("revoked");
        assertThatThrownBy(() -> passwordReset.reset(token, "yeni-sifre-1")).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> assisted.preview(token)).isInstanceOf(ResponseStatusException.class).hasMessageContaining("vaxtı");
        assertThat(jdbc.queryForObject("SELECT is_active FROM users WHERE email = ?", Boolean.class, email)).isFalse();

        jdbc.update("UPDATE assisted_salons SET invite_sent_at = ? WHERE business_id = ?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5)), biz);
        assertThat(assisted.resend(biz, "ops@booqi.az", null).get("status")).isEqualTo("invited");
        assertThat(jdbc.queryForObject("SELECT is_active FROM users WHERE email = ?", Boolean.class, email)).isTrue();
        passwordReset.reset(tokenFromMail(email), "yeni-sifre-1");
        assertThat(assisted.item(biz).get("status")).isEqualTo("claimed");
    }

    @Test
    void aRevokedSalonIsHiddenFromCustomersUntilResent() {
        String email = "hide" + DOMAIN;
        long biz = bid(create(email));
        approval.evict();
        assertThat(discovery.listed(biz)).isTrue();
        assisted.revoke(biz, "ops@booqi.az", null);
        assertThat(discovery.listed(biz)).isFalse();
        jdbc.update("UPDATE assisted_salons SET invite_sent_at = ? WHERE business_id = ?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5)), biz);
        assisted.resend(biz, "ops@booqi.az", null);
        assertThat(discovery.listed(biz)).isTrue();
    }

    @Test
    void resendIsThrottledAndRetiresTheOldLink() {
        String email = "resend" + DOMAIN;
        long biz = bid(create(email));
        String first = tokenFromMail(email);

        assertThatThrownBy(() -> assisted.resend(biz, "ops@booqi.az", null)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("gözləyin");

        jdbc.update("UPDATE assisted_salons SET invite_sent_at = ? WHERE business_id = ?", Timestamp.valueOf(LocalDateTime.now().minusMinutes(5)), biz);
        assisted.resend(biz, "ops@booqi.az", null);
        assertThat(mails(email)).isEqualTo(2);
        assertThatThrownBy(() -> passwordReset.reset(first, "yeni-sifre-1")).isInstanceOf(ResponseStatusException.class);
        assertThat(assisted.item(biz).get("inviteCount")).isEqualTo(2);
    }

    @Test
    void anExistingAccountIsRefusedAndNothingIsCreated() {
        String email = "taken" + DOMAIN;
        jdbc.update("INSERT INTO users (email, password_hash, role, email_verified, is_active) VALUES (?, ?, 'CUSTOMER', TRUE, TRUE)",
                email, encoder.encode("secret-pass-1"));
        int businesses = jdbc.queryForObject("SELECT COUNT(*) FROM businesses", Integer.class);

        assertThatThrownBy(() -> create(email.toUpperCase())).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("artıq booqi hesabı var");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM businesses", Integer.class)).isEqualTo(businesses);
        assertThat(mails(email)).isZero();

        // And a second assisted create for the same address is refused too (idempotent on the email).
        create("twice" + DOMAIN);
        assertThatThrownBy(() -> create("twice" + DOMAIN)).isInstanceOf(ResponseStatusException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM assisted_salons WHERE owner_email = ?", Integer.class, "twice" + DOMAIN)).isEqualTo(1);
    }

    @Test
    void creationIsCappedPerAdminPerHour() {
        jdbc.update("DELETE FROM assisted_salons WHERE created_by_email = 'bulk@booqi.az'");
        long ownerId = jdbc.queryForObject("INSERT INTO users (email, password_hash, role) VALUES (?, 'x', 'BUSINESS_OWNER') RETURNING id", Long.class, "cap-owner" + DOMAIN);
        long b = jdbc.queryForObject("INSERT INTO businesses (name, owner_id) VALUES ('cap', ?) RETURNING id", Long.class, ownerId);
        // 30 rows made by admin 987654 in the last hour (one row per business is unique, so reuse via 30 businesses).
        for (int i = 0; i < AssistedSalonService.CREATES_PER_HOUR; i++) {
            long o = jdbc.queryForObject("INSERT INTO users (email, password_hash, role) VALUES (?, 'x', 'BUSINESS_OWNER') RETURNING id", Long.class, "cap" + i + DOMAIN);
            long bb = jdbc.queryForObject("INSERT INTO businesses (name, owner_id) VALUES ('cap', ?) RETURNING id", Long.class, o);
            jdbc.update("INSERT INTO assisted_salons (business_id, owner_user_id, owner_email, created_by_user_id, created_by_email) VALUES (?,?,?,987654,'bulk@booqi.az')",
                    bb, o, "cap" + i + DOMAIN);
        }
        assertThatThrownBy(() -> assisted.create(req("over" + DOMAIN), "bulk@booqi.az", 987654L)).isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Saatda");
        assertThat(b).isPositive();
    }

    @Test
    void funnelCountsCreatedAndClaimedBesideSelfServeSteps() {
        String email = "funnel" + DOMAIN;
        create(email);
        var today = java.time.LocalDate.now(FunnelReportService.ZONE);
        Map<String, Object> before = funnel.report(today, today, null, null);
        assertThat(step(before, "assisted_created")).containsEntry("unique", 1L);
        assertThat(step(before, "assisted_claimed")).containsEntry("unique", 0L);
        // The team-made salon does not inflate the self-serve steps.
        assertThat(step(before, "signup_created")).containsEntry("unique", 0L);
        assertThat(step(before, "business_created")).containsEntry("unique", 0L);
        assertThat(step(before, "application_approved")).containsEntry("unique", 0L);

        passwordReset.reset(tokenFromMail(email), "yeni-sifre-1");
        assertThat(step(funnel.report(today, today, null, null), "assisted_claimed")).containsEntry("unique", 1L);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> step(Map<String, Object> report, String key) {
        return ((List<Map<String, Object>>) report.get("steps")).stream().filter(s -> key.equals(s.get("key"))).findFirst().orElseThrow();
    }

    @Test
    void pinIsStoredOnTheBusinessAndReturned() {
        var r = new AssistedSalonService.CreateRequest("Pin Salon", "Pin Owner", "pin" + DOMAIN, null, "Nəsimi", "Nizami küç. 10",
                null, null, null, 40.4093, 49.8671);
        Map<String, Object> item = assisted.create(r, "admin@booqi.az", null);
        assertThat(((Number) item.get("latitude")).doubleValue()).isEqualTo(40.4093);
        assertThat(((Number) item.get("longitude")).doubleValue()).isEqualTo(49.8671);
        Map<String, Object> noPin = assisted.create(new AssistedSalonService.CreateRequest("No Pin", "No Pin", "nopin" + DOMAIN,
                null, null, "Nizami küç. 10", null, null, null), "admin@booqi.az", null);
        assertThat(noPin.get("latitude")).isNull();
        assertThatThrownBy(() -> assisted.create(new AssistedSalonService.CreateRequest("Far", "Far Far", "far" + DOMAIN,
                null, null, null, null, null, null, 52.2, 21.0), "admin@booqi.az", null)).isInstanceOf(ResponseStatusException.class);
    }
}
