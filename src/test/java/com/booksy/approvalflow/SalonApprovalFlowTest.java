package com.booksy.approvalflow;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

import com.booksy.auth.service.AuthService;
import com.booksy.business.api.BusinessProvisioningApi;
import com.booksy.business.service.BusinessApprovalService;
import com.booksy.business.service.SalonDiscoveryService;
import com.booksy.platform.approval.SalonApprovalState;

/**
 * Founder rule 2026-12-02: a new salon waits for booqi. Sign-up makes it PENDING and mails ops; customers
 * cannot see it; approve / reject queue the owner's email, inbox row (and push); the admin switch turns it off.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "support.ops-email=ops@appr-test.example",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class SalonApprovalFlowTest {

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
    @Autowired PasswordEncoder encoder;
    @Autowired BusinessProvisioningApi provisioning;
    @Autowired BusinessApprovalService approvals;
    @Autowired SalonApprovalState state;
    @Autowired SalonDiscoveryService discovery;
    @Autowired AuthService auth;

    @BeforeEach
    void clean() {
        jdbc.update("UPDATE platform_settings SET value = 'true' WHERE key = 'business.approval_required'");
        jdbc.update("DELETE FROM notification_log WHERE recipient_email LIKE '%@appr-test.example'");
        jdbc.update("DELETE FROM inbox_notifications WHERE owner_email LIKE '%@appr-test.example'");
        jdbc.update("UPDATE users SET business_id = NULL WHERE email LIKE '%@appr-test.example'");
        jdbc.update("DELETE FROM businesses WHERE owner_id IN (SELECT id FROM users WHERE email LIKE '%@appr-test.example')");
        jdbc.update("DELETE FROM users WHERE email LIKE '%@appr-test.example'");
        state.evict();
    }

    private long owner(String email) {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, role, first_name, last_name, email_verified, is_active) "
                + "VALUES (?, ?, 'BUSINESS_OWNER', 'Aysel', 'Məmmədova', TRUE, TRUE) RETURNING id", Long.class, email,
                encoder.encode("secret-pass-1"));
    }

    private String status(long businessId) {
        return jdbc.queryForObject("SELECT approval_status FROM businesses WHERE id = ?", String.class, businessId);
    }

    private int mails(String email, String type) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification_log WHERE recipient_email = ? AND type = ?",
                Integer.class, email, type);
    }

    private int inbox(String email, String type) throws InterruptedException {
        for (int i = 0; i < 50; i++) {   // SalonPushApi.notifyTeam is @Async
            Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM inbox_notifications WHERE owner_email = ? AND type = ?",
                    Integer.class, email, type);
            if (n != null && n > 0) return n;
            Thread.sleep(100);
        }
        return 0;
    }

    @Test
    void existingAndTestSeededSalonsAreApprovedByDefault() {
        long id = jdbc.queryForObject("INSERT INTO businesses (name, status) VALUES ('Nails studio Malik', 'ACTIVE') RETURNING id", Long.class);
        assertThat(status(id)).isEqualTo("APPROVED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM businesses WHERE approval_status <> 'APPROVED' AND approved_by = 'grandfathered (V430)'",
                Integer.class)).isZero();
    }

    @Test
    void signUpIsPendingHiddenAndMailsOps() {
        long uid = owner("new@appr-test.example");
        long biz = provisioning.provisionForOwner(uid, "Leyla Beauty");

        assertThat(status(biz)).isEqualTo("PENDING");
        assertThat(state.forUser(uid).blocked()).isTrue();
        assertThat(state.forUser(uid).status()).isEqualTo("PENDING");
        assertThat(discovery.listed(biz)).isFalse();
        assertThat(mails("ops@appr-test.example", "SUPPORT_REPLY")).isEqualTo(1);
        assertThat(auth.salonApproval(uid).status()).isEqualTo("PENDING");
        assertThat(auth.getProfile("new@appr-test.example")).containsEntry("approvalStatus", "PENDING");
        assertThat(approvals.counts().get("PENDING")).isGreaterThanOrEqualTo(1L);
        assertThat(approvals.list("PENDING", "Leyla", 0, 20).get("total")).isEqualTo(1L);
    }

    @Test
    void approveQueuesEmailInboxAndOpensTheSalon() throws Exception {
        long uid = owner("ok@appr-test.example");
        long biz = provisioning.provisionForOwner(uid, "Gözəllik Evi");

        Map<String, Object> item = approvals.approve(biz, "admin@booqi.az", null, "Zəng etdik, hər şey qaydasındadır");

        assertThat(item.get("approvalStatus")).isEqualTo("APPROVED");
        assertThat(item.get("approvedBy")).isEqualTo("admin@booqi.az");
        state.evict();
        assertThat(state.forUser(uid).blocked()).isFalse();
        assertThat(discovery.listed(biz)).isTrue();
        assertThat(mails("ok@appr-test.example", "SALON_APPROVED")).isEqualTo(1);
        String subject = jdbc.queryForObject("SELECT subject FROM notification_log WHERE recipient_email = ? AND type = 'SALON_APPROVED'",
                String.class, "ok@appr-test.example");
        assertThat(subject).contains("Salonunuz təsdiqləndi");
        assertThat(inbox("ok@appr-test.example", BusinessApprovalService.PUSH_APPROVED)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM audit_log WHERE entity_type = 'BUSINESS_APPLICATION' AND business_id = ?",
                Integer.class, biz)).isEqualTo(1);

        // Approving again is a no-op: no second email.
        approvals.approve(biz, "admin@booqi.az", null, null);
        assertThat(mails("ok@appr-test.example", "SALON_APPROVED")).isEqualTo(1);
    }

    @Test
    void rejectNeedsAReasonAndTellsTheOwnerWhy() throws Exception {
        long uid = owner("no@appr-test.example");
        long biz = provisioning.provisionForOwner(uid, "Test Salon");

        assertThatThrownBy(() -> approvals.reject(biz, "admin@booqi.az", null, "  ")).isInstanceOf(ResponseStatusException.class);
        approvals.reject(biz, "admin@booqi.az", null, "Ünvan və telefon təsdiqlənmədi");

        state.evict();
        assertThat(state.forUser(uid).status()).isEqualTo("REJECTED");
        assertThat(state.forUser(uid).rejectedReason()).isEqualTo("Ünvan və telefon təsdiqlənmədi");
        assertThat(discovery.listed(biz)).isFalse();
        String body = jdbc.queryForObject("SELECT body FROM notification_log WHERE recipient_email = ? AND type = 'SALON_REJECTED'",
                String.class, "no@appr-test.example");
        assertThat(body).contains("Ünvan və telefon təsdiqlənmədi");
        assertThat(inbox("no@appr-test.example", BusinessApprovalService.PUSH_REJECTED)).isEqualTo(1);
    }

    @Test
    void switchOffMeansNewSalonsAreApprovedAndASecondSalonInherits() {
        jdbc.update("UPDATE platform_settings SET value = 'false' WHERE key = 'business.approval_required'");
        long uid = owner("auto@appr-test.example");
        long biz = provisioning.provisionForOwner(uid, "Auto Salon");
        assertThat(status(biz)).isEqualTo("APPROVED");

        jdbc.update("UPDATE platform_settings SET value = 'true' WHERE key = 'business.approval_required'");
        assertThat(state.initialStatusFor(uid)).isEqualTo("APPROVED");   // an approved owner's next salon
        assertThat(state.initialStatusFor(null)).isEqualTo("PENDING");
    }
}
