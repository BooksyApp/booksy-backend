package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.dto.AuthResponse;
import com.booksy.auth.dto.LoginRequest;
import com.booksy.auth.model.RefreshToken;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.staff.api.MembershipApi;

/** One account, several contexts: sign-in, refresh, switch and "open my own salon" (regression cases 1, 2, 3, 6). */
class MultiRoleAuthTest {

    private UserRepository users;
    private RefreshTokenRepository refreshTokens;
    private JwtService jwt;
    private PasswordEncoder encoder;
    private MembershipApi memberships;
    private com.booksy.business.api.BusinessProvisioningApi provisioning;
    private com.booksy.platform.consent.ConsentLogService consentLog;
    private AuthService svc;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        refreshTokens = mock(RefreshTokenRepository.class);
        jwt = mock(JwtService.class);
        encoder = mock(PasswordEncoder.class);
        memberships = mock(MembershipApi.class);
        provisioning = mock(com.booksy.business.api.BusinessProvisioningApi.class);
        consentLog = mock(com.booksy.platform.consent.ConsentLogService.class);
        svc = new AuthService(users, refreshTokens, jwt, encoder, mock(com.booksy.platform.security.BlocklistGuard.class),
                mock(com.booksy.platform.security.AccessTokenDenylist.class), provisioning);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "contexts", new AccountContextService(memberships));
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "consentLog", consentLog);
        lenient().when(encoder.matches(any(), any())).thenReturn(true);
        lenient().when(jwt.generateAccessToken(any(), any(), any(), any(), any())).thenReturn("access");
        lenient().when(jwt.generateRefreshTokenValue()).thenReturn("refresh");
        lenient().when(jwt.getRefreshExpirationMs()).thenReturn(3_600_000L);
        lenient().when(memberships.pendingInvites(any())).thenReturn(List.of());
        lenient().when(memberships.salons(anyLong())).thenReturn(List.of());
    }

    private User account(long id, String email, String role, Long businessId) {
        User u = User.builder().id(id).email(email).passwordHash("h").role(role).isActive(true).emailVerified(true)
                .businessId(businessId).build();
        when(users.findByEmail(email)).thenReturn(Optional.of(u));
        when(users.findById(id)).thenReturn(Optional.of(u));
        return u;
    }

    private void assertToken(String app, String role, Long businessId) {
        verify(jwt).generateAccessToken(any(), eq(app), eq(role), any(), eq(businessId));
    }

    private AuthResponse login(String email, String app, String... caps) {
        return svc.login(new LoginRequest(email, "pw", app, caps.length == 0 ? null : List.of(caps)));
    }

    @Test
    @DisplayName("case 1: native accounts sign in to their own app with the same role, salon and audience as before")
    void nativeAccountsUnchanged() {
        account(1L, "c@x.test", "CUSTOMER", null);
        account(2L, "o@x.test", "BUSINESS_OWNER", 7L);
        account(3L, "s@x.test", "STAFF", 8L);
        account(4L, "a@x.test", "ADMIN", null);
        when(memberships.ownsSalon(2L)).thenReturn(true);

        AuthResponse c = login("c@x.test", "ios_customer");
        assertThat(c.role()).isEqualTo("CUSTOMER");
        assertThat(c.businessId()).isNull();
        assertThat(c.app()).isEqualTo("web");
        AuthResponse o = login("o@x.test", "ios_business");
        assertThat(o.role()).isEqualTo("BUSINESS_OWNER");
        assertThat(o.businessId()).isEqualTo(7L);
        AuthResponse s = login("s@x.test", "hub");
        assertThat(s.role()).isEqualTo("STAFF");
        assertThat(s.businessId()).isEqualTo(8L);
        assertThat(login("a@x.test", "admin").role()).isEqualTo("ADMIN");

        verify(jwt).generateAccessToken("c@x.test", "web", "CUSTOMER", 1L, null);
        verify(jwt).generateAccessToken("o@x.test", "hub", "BUSINESS_OWNER", 2L, 7L);
        verify(jwt).generateAccessToken("s@x.test", "hub", "STAFF", 3L, 8L);
        verify(jwt).generateAccessToken("a@x.test", "admin", "ADMIN", 4L, null);
    }

    @Test
    @DisplayName("case 1: an app-less (very old) client gets the account's own app, as before")
    void noAppMeansNativeApp() {
        account(2L, "o@x.test", "BUSINESS_OWNER", 7L);
        when(memberships.ownsSalon(2L)).thenReturn(true);
        assertThat(login("o@x.test", null).app()).isEqualTo("hub");
        assertToken("hub", "BUSINESS_OWNER", 7L);
    }

    @Test
    @DisplayName("case 1: the admin account is refused by the customer and salon apps, a customer by admin")
    void adminStaysSeparate() {
        account(4L, "a@x.test", "ADMIN", null);
        account(1L, "c@x.test", "CUSTOMER", null);
        assertThatThrownBy(() -> login("a@x.test", "web", "multiContext")).hasMessageContaining("ACCOUNT_IS_ADMIN");
        assertThatThrownBy(() -> login("a@x.test", "hub", "multiContext")).hasMessageContaining("ACCOUNT_IS_ADMIN");
        assertThatThrownBy(() -> login("c@x.test", "admin", "multiContext")).hasMessageContaining("ACCOUNT_IS_CUSTOMER");
    }

    @Test
    @DisplayName("case 1: an old build (no capability) with a nothing-to-open customer keeps ACCOUNT_IS_CUSTOMER")
    void oldBuildKeepsTheCustomerRefusal() {
        account(1L, "c@x.test", "CUSTOMER", null);
        assertThatThrownBy(() -> login("c@x.test", "ios_business")).hasMessageContaining("ACCOUNT_IS_CUSTOMER");
        // ...but a new build can sign in and show the "no salon yet" screen
        AuthResponse r = login("c@x.test", "ios_business", "multiContext");
        assertThat(r.app()).isEqualTo("hub");
        assertThat(r.role()).isEqualTo("STAFF");
        assertThat(r.businessId()).isNull();
    }

    @Test
    @DisplayName("case 2: a customer who became staff signs in to the Business app as STAFF of that salon, and to the customer app as CUSTOMER")
    void customerBornStaff() {
        account(5L, "dual@x.test", "CUSTOMER", null);
        when(memberships.hasSalonAccess(5L)).thenReturn(true);
        when(memberships.ownsSalon(5L)).thenReturn(false);
        when(memberships.salons(5L)).thenReturn(List.of(new MembershipApi.Salon(31L, "Salon", "TEAM", "Staff", List.of())));

        // old Business app payload: no caps at all
        AuthResponse hub = login("dual@x.test", "android_business");
        assertThat(hub.role()).isEqualTo("STAFF");
        assertThat(hub.businessId()).isEqualTo(31L);
        assertThat(hub.app()).isEqualTo("hub");
        verify(jwt).generateAccessToken("dual@x.test", "hub", "STAFF", 5L, 31L);

        // same account, customer app
        AuthResponse web = login("dual@x.test", "ios_customer");
        assertThat(web.role()).isEqualTo("CUSTOMER");
        assertThat(web.businessId()).isNull();
        verify(jwt).generateAccessToken("dual@x.test", "web", "CUSTOMER", 5L, null);
    }

    @Test
    @DisplayName("case 2: a customer with only a pending invite may open the salon app")
    void pendingInviteIsEnough() {
        account(6L, "inv@x.test", "CUSTOMER", null);
        when(memberships.pendingInvites("inv@x.test")).thenReturn(List.of(new MembershipApi.PendingInvite(1L, 31L, "Salon")));
        assertThat(login("inv@x.test", "hub").app()).isEqualTo("hub");
    }

    @Test
    @DisplayName("case 6: a customer-born owner is BUSINESS_OWNER in the salon app")
    void customerBornOwner() {
        account(8L, "own@x.test", "CUSTOMER", 55L);
        when(memberships.hasSalonAccess(8L)).thenReturn(true);
        when(memberships.ownsSalon(8L)).thenReturn(true);
        AuthResponse r = login("own@x.test", "hub");
        assertThat(r.role()).isEqualTo("BUSINESS_OWNER");
        assertThat(r.businessId()).isEqualTo(55L);
    }

    private RefreshToken stored(long userId, String app) {
        RefreshToken t = RefreshToken.builder().id(9L).userId(userId).token("h").app(app)
                .expiresAt(LocalDateTime.now().plusDays(1)).build();
        when(refreshTokens.findByToken(any())).thenReturn(Optional.of(t));
        return t;
    }

    @Test
    @DisplayName("case 3: refresh keeps the app the token was issued for (hub refresh of a customer-born staff stays hub)")
    void refreshKeepsApp() {
        account(5L, "dual@x.test", "CUSTOMER", null);
        when(memberships.hasSalonAccess(5L)).thenReturn(true);
        when(memberships.salons(5L)).thenReturn(List.of(new MembershipApi.Salon(31L, "Salon", "TEAM", "Staff", List.of())));

        stored(5L, "hub");
        AuthResponse hub = svc.refresh("raw");
        assertThat(hub.app()).isEqualTo("hub");
        verify(jwt).generateAccessToken("dual@x.test", "hub", "STAFF", 5L, 31L);

        stored(5L, "web");
        assertThat(svc.refresh("raw").app()).isEqualTo("web");
        verify(jwt).generateAccessToken("dual@x.test", "web", "CUSTOMER", 5L, null);

        // the new pair is stored for the same app
        ArgumentCaptor<RefreshToken> saved = ArgumentCaptor.forClass(RefreshToken.class);
        verify(refreshTokens, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).anyMatch(t -> "hub".equals(t.getApp()) && t.getUsedAt() == null);
    }

    @Test
    @DisplayName("case 3: a refresh token from before the app column falls back to the account's own app")
    void refreshWithoutStoredApp() {
        account(1L, "c@x.test", "CUSTOMER", null);
        stored(1L, null);
        assertThat(svc.refresh("raw").app()).isEqualTo("web");
    }

    @Test
    @DisplayName("case 3: replaying a rotated refresh token still revokes the whole family")
    void replayStillRevokes() {
        RefreshToken used = stored(5L, "hub");
        used.setUsedAt(LocalDateTime.now().minusMinutes(1));
        assertThatThrownBy(() -> svc.refresh("raw")).isInstanceOf(ResponseStatusException.class).hasMessageContaining("reuse");
        verify(refreshTokens).deleteByUserId(5L);
    }

    @Test
    @DisplayName("switch: a salon person gets a hub session from a customer session, an admin only admin, no password")
    void switchContext() {
        account(5L, "dual@x.test", "CUSTOMER", null);
        when(memberships.hasSalonAccess(5L)).thenReturn(true);
        when(memberships.salons(5L)).thenReturn(List.of(new MembershipApi.Salon(31L, "Salon", "TEAM", "Staff", List.of())));
        assertThat(svc.switchContext("dual@x.test", "hub").role()).isEqualTo("STAFF");
        assertThat(svc.switchContext("dual@x.test", "web").role()).isEqualTo("CUSTOMER");

        account(4L, "a@x.test", "ADMIN", null);
        assertThatThrownBy(() -> svc.switchContext("a@x.test", "web")).hasMessageContaining("ACCOUNT_IS_ADMIN");
        assertThatThrownBy(() -> svc.switchContext("dual@x.test", null)).hasMessageContaining("400");
    }

    @Test
    @DisplayName("case 6: a customer opens a salon: provisioned, consent logged, hub session as owner")
    void openOwnSalon() {
        User u = account(8L, "c@x.test", "CUSTOMER", null);
        when(provisioning.provisionForOwner(8L, "Mənim salonum")).thenReturn(77L);
        when(memberships.ownsSalon(8L)).thenReturn(false, true);   // before, then after provisioning
        when(memberships.hasSalonAccess(8L)).thenReturn(true);

        var consent = new com.booksy.auth.dto.RegisterRequest.Consent(true, "v3", false, null);
        AuthResponse r = svc.openOwnSalon("c@x.test", "Mənim salonum", consent);

        verify(provisioning).provisionForOwner(8L, "Mənim salonum");
        verify(consentLog).recordTermsAcceptance(8L, "c@x.test", 77L, "v3", "me_salon", true);
        assertThat(u.getBusinessId()).isEqualTo(77L);
        assertThat(r.app()).isEqualTo("hub");
        assertThat(r.role()).isEqualTo("BUSINESS_OWNER");
        assertThat(r.businessId()).isEqualTo(77L);
    }

    @Test
    @DisplayName("case 6: an account that already owns a salon, an admin, or a nameless request cannot open another")
    void openOwnSalonRefusals() {
        account(8L, "own@x.test", "CUSTOMER", 5L);
        when(memberships.ownsSalon(8L)).thenReturn(true);
        assertThatThrownBy(() -> svc.openOwnSalon("own@x.test", "X", null))
                .isInstanceOfSatisfying(com.booksy.platform.web.CodedStatusException.class,
                        e -> assertThat(e.getCode()).isEqualTo("ALREADY_OWNS_SALON"));
        account(4L, "a@x.test", "ADMIN", null);
        assertThatThrownBy(() -> svc.openOwnSalon("a@x.test", "X", null)).hasMessageContaining("403");
        account(1L, "c@x.test", "CUSTOMER", null);
        assertThatThrownBy(() -> svc.openOwnSalon("c@x.test", " ", null)).hasMessageContaining("400");
        verify(provisioning, never()).provisionForOwner(anyLong(), any());
    }

    @Test
    @DisplayName("contexts: every non-admin is a customer; an admin has none")
    void contexts() {
        account(5L, "dual@x.test", "CUSTOMER", null);
        when(memberships.salons(5L)).thenReturn(List.of(new MembershipApi.Salon(31L, "Salon", "TEAM", "Staff", List.of("a"))));
        when(memberships.pendingInvites("dual@x.test")).thenReturn(List.of(new MembershipApi.PendingInvite(3L, 32L, "Other")));
        var c = svc.contexts("dual@x.test", "web");
        assertThat(c.customer()).isTrue();
        assertThat(c.salons()).hasSize(1);
        assertThat(c.salons().get(0).relation()).isEqualTo("TEAM");
        assertThat(c.pendingInvites()).extracting("salonName").containsExactly("Other");
        assertThat(c.canOpenSalon()).isTrue();
        assertThat(c.app()).isEqualTo("web");

        account(4L, "a@x.test", "ADMIN", null);
        var a = svc.contexts("a@x.test", "admin");
        assertThat(a.customer()).isFalse();
        assertThat(a.canOpenSalon()).isFalse();
    }
}
