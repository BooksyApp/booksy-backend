package com.booksy.staff;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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

import com.booksy.platform.web.CodedStatusException;
import com.booksy.staff.dto.StaffCreateRequest;
import com.booksy.staff.dto.StaffDto;
import com.booksy.staff.service.StaffInviteService;
import com.booksy.staff.service.StaffService;

/**
 * Founder rule: a salon cannot add a team member silently. Email is required, the invitation
 * is sent on create, the owner's own profile is exempt, and the status is visible per member.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK,
        properties = {
                "spring.cache.type=none",
                "spring.autoconfigure.exclude="
                        + "org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration,"
                        + "org.springframework.boot.autoconfigure.data.redis.RedisRepositoriesAutoConfiguration"
        })
@ActiveProfiles("test")
@Testcontainers(disabledWithoutDocker = true)
class StaffInviteRequiredTest {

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
    @Autowired StaffService staff;
    @Autowired StaffInviteService invites;
    @Autowired PasswordEncoder encoder;

    static final long SALON = 9141;
    static final long OTHER_SALON = 9142;
    long owner;

    @BeforeEach
    void seed() {
        jdbc.update("DELETE FROM staff_invites WHERE business_id IN (?, ?)", SALON, OTHER_SALON);
        jdbc.update("DELETE FROM staff WHERE business_id IN (?, ?)", SALON, OTHER_SALON);
        jdbc.update("DELETE FROM notification_log WHERE recipient_email LIKE '%@inv-test.example'");
        jdbc.update("UPDATE businesses SET owner_id = NULL WHERE id IN (?, ?)", SALON, OTHER_SALON);
        jdbc.update("DELETE FROM users WHERE email LIKE '%@inv-test.example'");
        owner = user("owner@inv-test.example", "BUSINESS_OWNER", null);
        jdbc.update("INSERT INTO businesses (id, name, status, owner_id) VALUES (?, 'Salon', 'ACTIVE', ?) "
                + "ON CONFLICT (id) DO UPDATE SET owner_id = EXCLUDED.owner_id", SALON, owner);
        jdbc.update("INSERT INTO businesses (id, name, status) VALUES (?, 'Other', 'ACTIVE') ON CONFLICT (id) DO NOTHING",
                OTHER_SALON);
    }

    private long user(String email, String role, Long businessId) {
        return jdbc.queryForObject("INSERT INTO users (email, password_hash, role, business_id, email_verified, is_active) "
                + "VALUES (?, ?, ?, ?, TRUE, TRUE) RETURNING id", Long.class, email, encoder.encode("secret-pass-1"),
                role, businessId);
    }

    private static StaffCreateRequest req(String name, String email) {
        return new StaffCreateRequest(SALON, name, email, null, null, null, null, null, null, null);
    }

    private int invitesFor(long staffId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM staff_invites WHERE staff_id = ?", Integer.class, staffId);
    }

    private int mails(String email) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM notification_log WHERE recipient_email = ? AND type = 'STAFF_INVITE'",
                Integer.class, email);
    }

    /** The raw token is only in the emailed link; tests create their own invite row with a known token. */
    private String knownToken(long staffId, String email, long businessId) {
        String token = "tok-" + staffId;
        jdbc.update("INSERT INTO staff_invites (business_id, staff_id, email, token_hash, expires_at) "
                + "VALUES (?, ?, ?, encode(sha256(convert_to(?, 'UTF8')), 'hex'), NOW() + INTERVAL '1 day')",
                businessId, staffId, email, token);
        return token;
    }

    @Test
    void createWithoutEmailIsRejected() {
        // Not the owner's first self-profile: there is already a member.
        staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        assertThatThrownBy(() -> staff.create(req("Leyla", null), owner))
                .isInstanceOf(CodedStatusException.class)
                .satisfies(e -> assertThat(((CodedStatusException) e).getCode()).isEqualTo("STAFF_EMAIL_REQUIRED"));
        assertThatThrownBy(() -> staff.create(req("Leyla", "  "), null))
                .isInstanceOf(CodedStatusException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE business_id = ?", Integer.class, SALON)).isEqualTo(1);
    }

    @Test
    void createWithEmailInvitesAndQueuesTheEmail() {
        StaffDto d = staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        assertThat(d.inviteStatus()).isEqualTo("SENT");
        assertThat(d.inviteExpiresAt()).isNotNull();
        assertThat(invitesFor(d.id())).isEqualTo(1);
        assertThat(mails("aysel@inv-test.example")).isEqualTo(1);
        assertThat(staff.withInviteStatus(staff.getAllByBusiness(SALON)).get(0).inviteStatus()).isEqualTo("SENT");
    }

    @Test
    void duplicateEmailInTheSameSalonIsRejected() {
        staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        assertThatThrownBy(() -> staff.create(req("Aysel 2", "AYSEL@inv-test.example"), owner))
                .isInstanceOf(CodedStatusException.class)
                .satisfies(e -> assertThat(((CodedStatusException) e).getCode()).isEqualTo("STAFF_EMAIL_EXISTS"));
    }

    @Test
    void aMailThatCannotBeQueuedKeepsTheMemberAndAnswersFailed() {
        StaffDto d = staff.create(req("Nobody", "nobody@booqi.invalid"), owner);
        assertThat(d.inviteStatus()).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM staff WHERE id = ?", Integer.class, d.id())).isEqualTo(1);
        assertThat(staff.withInviteStatus(d).inviteStatus()).isEqualTo("FAILED");
    }

    @Test
    void theOwnersOwnFirstProfileNeedsNoEmailAndIsNotInvited() {
        StaffDto me = staff.create(req("Owner Self", null), owner);   // sign-up wizard "Just me"
        assertThat(me.email()).isEqualTo("owner@inv-test.example");
        assertThat(me.inviteStatus()).isEqualTo("ACCEPTED");
        assertThat(invitesFor(me.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT user_id FROM staff WHERE id = ?", Long.class, me.id())).isEqualTo(owner);
    }

    @Test
    void theOwnerAddingThemselvesWithTheirEmailIsLinkedNotInvited() {
        staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        StaffDto me = staff.create(req("Owner Self", "owner@inv-test.example"), owner);
        assertThat(me.inviteStatus()).isEqualTo("ACCEPTED");
        assertThat(invitesFor(me.id())).isZero();
    }

    @Test
    void resendRevokesTheOldLinkAndSendsANewOne() {
        StaffDto d = staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        Map<String, Object> r = invites.invite(d.id());
        assertThat(r.get("status")).isEqualTo("SENT");
        assertThat(invitesFor(d.id())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM staff_invites WHERE staff_id = ? AND revoked_at IS NULL",
                Integer.class, d.id())).isEqualTo(1);
        assertThat(mails("aysel@inv-test.example")).isEqualTo(2);
    }

    @Test
    void changingTheEmailOfAMemberWhoHasNotJoinedReInvitesTheNewAddress() {
        StaffDto d = staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        StaffDto u = staff.update(d.id(), new StaffCreateRequest(null, null, "aysel.new@inv-test.example",
                null, null, null, null, null, null, null));
        assertThat(u.inviteStatus()).isEqualTo("SENT");
        assertThat(mails("aysel.new@inv-test.example")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT email FROM staff_invites WHERE staff_id = ? AND revoked_at IS NULL",
                String.class, d.id())).isEqualTo("aysel.new@inv-test.example");
        // Same address again (other case): no new mail.
        staff.update(d.id(), new StaffCreateRequest(null, null, "AYSEL.NEW@inv-test.example",
                null, null, null, null, null, null, null));
        assertThat(mails("aysel.new@inv-test.example")).isEqualTo(1);
        // The address can be changed, not removed.
        assertThatThrownBy(() -> staff.update(d.id(), new StaffCreateRequest(null, null, "",
                null, null, null, null, null, null, null))).isInstanceOf(CodedStatusException.class);
    }

    @Test
    void expiredInviteShowsExpired() {
        StaffDto d = staff.create(req("Aysel", "aysel@inv-test.example"), owner);
        // expires_at is written and compared in the app's local time (as invite() / openInvite do).
        jdbc.update("UPDATE staff_invites SET expires_at = ? WHERE staff_id = ?",
                java.time.LocalDateTime.now().minusHours(1), d.id());
        assertThat(staff.withInviteStatus(d).inviteStatus()).isEqualTo("EXPIRED");
    }

    // ---- Current behaviour of accept() for an address that already has an account (documented, not changed) ----

    @Test
    void currentBehaviour_existingCustomerAccountCannotAccept() {
        user("client@inv-test.example", "CUSTOMER", null);
        StaffDto d = staff.create(req("Client", "client@inv-test.example"), owner);
        String token = knownToken(d.id(), "client@inv-test.example", SALON);
        assertThatThrownBy(() -> invites.accept(token, null, null, "secret-pass-1"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("customer account");
        assertThat(jdbc.queryForObject("SELECT user_id FROM staff WHERE id = ?", Long.class, d.id())).isNull();
        assertThat(jdbc.queryForObject("SELECT role FROM users WHERE email = 'client@inv-test.example'", String.class))
                .isEqualTo("CUSTOMER");
    }

    @Test
    void currentBehaviour_staffOfAnotherSalonJoinsWithTheSameAccountButKeepsTheirOldHomeSalon() {
        long other = user("pro@inv-test.example", "STAFF", OTHER_SALON);
        jdbc.update("INSERT INTO staff (business_id, name, email, user_id, is_active) VALUES (?, 'Pro', "
                + "'pro@inv-test.example', ?, TRUE)", OTHER_SALON, other);
        StaffDto d = staff.create(req("Pro", "pro@inv-test.example"), owner);
        String token = knownToken(d.id(), "pro@inv-test.example", SALON);

        Map<String, Object> out = invites.accept(token, null, null, "secret-pass-1");

        assertThat(out.get("email")).isEqualTo("pro@inv-test.example");
        assertThat(jdbc.queryForObject("SELECT user_id FROM staff WHERE id = ?", Long.class, d.id())).isEqualTo(other);
        // users.business_id (what sign-in puts in the token as the home salon) is NOT moved:
        // the person still lands in the first salon; the new one is reachable only by its id.
        List<Map<String, Object>> u = jdbc.queryForList("SELECT role, business_id FROM users WHERE id = ?", other);
        assertThat(u.get(0).get("role")).isEqualTo("STAFF");
        assertThat(((Number) u.get(0).get("business_id")).longValue()).isEqualTo(OTHER_SALON);
    }

    @Test
    void currentBehaviour_wrongPasswordForAnExistingAccountIsRefused() {
        user("pro2@inv-test.example", "STAFF", OTHER_SALON);
        StaffDto d = staff.create(req("Pro2", "pro2@inv-test.example"), owner);
        String token = knownToken(d.id(), "pro2@inv-test.example", SALON);
        assertThatThrownBy(() -> invites.accept(token, null, null, "wrong-password"))
                .isInstanceOf(ResponseStatusException.class);
    }
}
