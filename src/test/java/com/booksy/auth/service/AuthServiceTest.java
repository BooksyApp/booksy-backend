package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.dto.LoginRequest;
import com.booksy.auth.model.RefreshToken;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.platform.security.AccessTokenDenylist;

/**
 * #86: config-gated "email must be verified" login check.
 * #117: nightly purge of expired refresh tokens.
 */
class AuthServiceTest {

    private UserRepository users;
    private RefreshTokenRepository refreshTokens;
    private JwtService jwt;
    private PasswordEncoder encoder;
    private com.booksy.platform.security.BlocklistGuard blocklist;
    private AccessTokenDenylist denylist;
    private com.booksy.business.api.BusinessProvisioningApi provisioning;
    private AuthService svc;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        refreshTokens = mock(RefreshTokenRepository.class);
        jwt = mock(JwtService.class);
        encoder = mock(PasswordEncoder.class);
        blocklist = mock(com.booksy.platform.security.BlocklistGuard.class);
        denylist = mock(AccessTokenDenylist.class);
        provisioning = mock(com.booksy.business.api.BusinessProvisioningApi.class);
        svc = new AuthService(users, refreshTokens, jwt, encoder, blocklist, denylist, provisioning);
        lenient().when(provisioning.provisionForOwner(org.mockito.ArgumentMatchers.anyLong(), any())).thenReturn(7L);

        lenient().when(blocklist.isBlocked(any(), any())).thenReturn(false);
        lenient().when(encoder.matches(any(), any())).thenReturn(true);
        lenient().when(jwt.generateAccessToken(any(), any(), any(), any(), any())).thenReturn("access");
        lenient().when(jwt.generateRefreshTokenValue()).thenReturn("refresh");
        lenient().when(jwt.getRefreshExpirationMs()).thenReturn(3_600_000L);
    }

    private User user(boolean emailVerified) {
        return User.builder()
                .id(1L).email("a@x.test").passwordHash("hash")
                .role("CUSTOMER").isActive(true).emailVerified(emailVerified)
                .build();
    }

    @Test
    @DisplayName("#86: with the flag off, an unverified email still logs in")
    void unverifiedLoginAllowedByDefault() {
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(user(false)));

        assertThat(svc.login(new LoginRequest("a@x.test", "pw"))).isNotNull();
    }

    @Test
    @DisplayName("#86: with the flag on, an unverified email is rejected with 403")
    void unverifiedLoginBlockedWhenRequired() {
        ReflectionTestUtils.setField(svc, "requireEmailVerified", true);
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(user(false)));

        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403");
    }

    @Test
    @DisplayName("#86: with the flag on, a verified email logs in normally")
    void verifiedLoginAllowedWhenRequired() {
        ReflectionTestUtils.setField(svc, "requireEmailVerified", true);
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(user(true)));

        assertThat(svc.login(new LoginRequest("a@x.test", "pw"))).isNotNull();
    }

    @Test
    @DisplayName("UX-5: a customer can register with only email and password")
    void customerRegistersWithoutNameOrPhone() {
        when(encoder.encode(any())).thenReturn("hash");
        when(users.existsByEmail("new@x.test")).thenReturn(false);
        when(users.save(any(User.class))).thenAnswer(i -> {
            User u = i.getArgument(0);
            if (u.getId() == null) u.setId(5L);
            return u;
        });

        var res = svc.register(new com.booksy.auth.dto.RegisterRequest(
                null, null, "new@x.test", "password1", null, "CUSTOMER", null));

        org.mockito.ArgumentCaptor<User> saved = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(users, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues().get(0).getFirstName()).isNull();
        assertThat(saved.getAllValues().get(0).getPhone()).isNull();
        // no "null null": the account is shown by the email's local part until it has a name
        assertThat(res.fullName()).isEqualTo("new");
    }

    @Test
    @DisplayName("UX-5: a salon owner still has to give a name")
    void ownerRegistrationStillNeedsAName() {
        when(users.existsByEmail("owner@x.test")).thenReturn(false);

        assertThatThrownBy(() -> svc.register(new com.booksy.auth.dto.RegisterRequest(
                null, null, "owner@x.test", "password1", null, "BUSINESS_OWNER", "Salon")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("First name is required");
    }

    @Test
    @DisplayName("#117: the purge job deletes refresh tokens past their expiry")
    void purgeDeletesExpired() {
        svc.purgeExpiredRefreshTokens();

        verify(refreshTokens).deleteByExpiresAtBefore(any(LocalDateTime.class));
    }

    @Test
    @DisplayName("#76: replaying an already-rotated refresh token revokes the whole family")
    void refreshTokenReuseRevokesFamily() {
        RefreshToken used = RefreshToken.builder()
                .id(3L).userId(9L).token("hash")
                .expiresAt(LocalDateTime.now().plusDays(1))
                .usedAt(LocalDateTime.now().minusMinutes(2))   // already rotated
                .build();
        when(refreshTokens.findByToken(any())).thenReturn(Optional.of(used));

        assertThatThrownBy(() -> svc.refresh("whatever"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("reuse detected");
        verify(refreshTokens).deleteByUserId(9L);
    }

    @Test
    @DisplayName("#76: a fresh refresh token is rotated (kept, marked used) not deleted")
    void refreshRotatesByMarkingUsed() {
        RefreshToken fresh = RefreshToken.builder()
                .id(4L).userId(1L).token("hash")
                .expiresAt(LocalDateTime.now().plusDays(1))
                .build();
        when(refreshTokens.findByToken(any())).thenReturn(Optional.of(fresh));
        when(users.findById(1L)).thenReturn(Optional.of(user(true)));

        svc.refresh("whatever");

        assertThat(fresh.getUsedAt()).isNotNull();
        verify(refreshTokens).save(fresh);
        verify(refreshTokens, org.mockito.Mockito.never()).delete(fresh);
    }

    @Test
    @DisplayName("#77: logout adds the access-token jti to the denylist")
    void logoutRevokesAccessToken() {
        io.jsonwebtoken.Claims claims = mock(io.jsonwebtoken.Claims.class);
        when(claims.getId()).thenReturn("jti-123");
        when(claims.get("userId")).thenReturn(7L); // numeric claim of a pre-UUID token still works
        when(claims.getExpiration()).thenReturn(new java.util.Date(System.currentTimeMillis() + 60_000));
        when(jwt.extractRawToken("Bearer abc")).thenReturn("abc");
        when(jwt.parseToken("abc")).thenReturn(claims);
        when(refreshTokens.findByToken(any())).thenReturn(Optional.empty());

        svc.logout("rt", "Bearer abc");

        verify(denylist).revoke(org.mockito.ArgumentMatchers.eq("jti-123"),
                org.mockito.ArgumentMatchers.eq(7L), any());
    }

    @Test
    @DisplayName("#88: a locked account is rejected with 429 before the password is checked")
    void lockedAccountRejected() {
        User u = user(true);
        u.setLockedUntil(LocalDateTime.now().plusMinutes(10));
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(u));

        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("429");
    }

    @Test
    @DisplayName("#88: repeated wrong passwords increment the counter and lock at the threshold")
    void wrongPasswordLocksAtThreshold() {
        ReflectionTestUtils.setField(svc, "lockoutMaxAttempts", 3);
        ReflectionTestUtils.setField(svc, "lockoutBaseCooldownSeconds", 60L);
        ReflectionTestUtils.setField(svc, "lockoutMaxCooldownSeconds", 3600L);
        when(encoder.matches(any(), any())).thenReturn(false);
        User u = user(true);
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(u));

        for (int i = 0; i < 3; i++) {
            assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "bad")))
                    .isInstanceOf(ResponseStatusException.class);
        }
        assertThat(u.getFailedLoginCount()).isEqualTo(3);
        assertThat(u.getLockedUntil()).isAfter(LocalDateTime.now());
    }

    @Test
    @DisplayName("#88: a successful login clears the failed-attempt counter")
    void successResetsCounter() {
        User u = user(true);
        u.setFailedLoginCount(4);
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(u));

        svc.login(new LoginRequest("a@x.test", "pw"));

        assertThat(u.getFailedLoginCount()).isZero();
    }

    // ---------------------------------------------------------------- ISO-01: one app per account

    private User withRole(String role) {
        return User.builder().id(1L).email("a@x.test").passwordHash("hash").role(role).isActive(true).emailVerified(true).build();
    }

    @Test
    @DisplayName("ISO-01: an owner without a customer account cannot sign in to web → 403 ACCOUNT_IS_BUSINESS")
    void ownerCannotSignInToWeb() {
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("BUSINESS_OWNER")));
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw", "web")))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("403").hasMessageContaining("ACCOUNT_IS_BUSINESS");
        org.mockito.Mockito.verify(refreshTokens, org.mockito.Mockito.never()).save(any());
    }

    @Test
    @DisplayName("ISO-01: admin on hub or web, customer on hub, owner on admin → 403 with the account's own app")
    void wrongAppIsRefused() {
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("ADMIN")));
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw", "hub"))).hasMessageContaining("ACCOUNT_IS_ADMIN");
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw", "web"))).hasMessageContaining("ACCOUNT_IS_ADMIN");
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("CUSTOMER")));
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw", "hub"))).hasMessageContaining("ACCOUNT_IS_CUSTOMER");
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("BUSINESS_OWNER")));
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw", "admin"))).hasMessageContaining("ACCOUNT_IS_BUSINESS");
    }

    @Test
    @DisplayName("ISO-01: each account signs in to its own app, and an old client without app still signs in")
    void rightAppSignsIn() {
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("BUSINESS_OWNER")));
        assertThat(svc.login(new LoginRequest("a@x.test", "pw", "hub"))).isNotNull();
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("STAFF")));
        assertThat(svc.login(new LoginRequest("a@x.test", "pw", "HUB"))).isNotNull();
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("CUSTOMER")));
        assertThat(svc.login(new LoginRequest("a@x.test", "pw", "web"))).isNotNull();
        assertThat(svc.login(new LoginRequest("a@x.test", "pw"))).isNotNull();
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("ADMIN")));
        assertThat(svc.login(new LoginRequest("a@x.test", "pw", "admin"))).isNotNull();
    }

    @Test
    @DisplayName("ISO-01: the app check runs after the password — a wrong password stays a plain 401")
    void wrongPasswordStill401() {
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("BUSINESS_OWNER")));
        when(encoder.matches(any(), any())).thenReturn(false);
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "bad", "web")))
                .hasMessageContaining("401").hasMessageNotContaining("ACCOUNT_IS");
    }

    @Test
    @DisplayName("ISO-01: an unknown app name → 400")
    void unknownApp() {
        when(users.findByEmail("a@x.test")).thenReturn(Optional.of(withRole("CUSTOMER")));
        assertThatThrownBy(() -> svc.login(new LoginRequest("a@x.test", "pw", "mobile"))).hasMessageContaining("400");
    }
}
