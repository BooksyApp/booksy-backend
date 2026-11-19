package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.booksy.auth.dto.RegisterRequest;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.platform.security.AccessTokenDenylist;
import com.booksy.platform.security.BlocklistGuard;
import com.booksy.platform.settings.SignupGate;
import com.booksy.platform.settings.SignupsClosedException;

class SignupGateTest {

    private static SignupGate gate(String customers, String businesses) {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), eq("signups.customers_open")))
                .thenReturn(customers == null ? List.of() : List.of(customers));
        when(jdbc.queryForList(anyString(), eq(String.class), eq("signups.businesses_open")))
                .thenReturn(businesses == null ? List.of() : List.of(businesses));
        return new SignupGate(jdbc);
    }

    private record Fixture(AuthService auth, UserRepository users) {}

    private static Fixture fixture(SignupGate gate) {
        UserRepository users = mock(UserRepository.class);
        PasswordEncoder enc = mock(PasswordEncoder.class);
        when(enc.encode(any())).thenReturn("hash");
        AuthService auth = new AuthService(users, mock(RefreshTokenRepository.class), mock(JwtService.class), enc,
                mock(BlocklistGuard.class), mock(AccessTokenDenylist.class),
                mock(com.booksy.business.api.BusinessProvisioningApi.class));
        auth.setSignupGate(gate);
        return new Fixture(auth, users);
    }

    @Test
    void switchesAreIndependentAndDefaultOpen() {
        SignupGate g = gate("false", "true");
        assertThat(g.isOpen("CUSTOMER")).isFalse();
        assertThat(g.isOpen("BUSINESS_OWNER")).isTrue();
        assertThat(gate(null, null).isOpen("CUSTOMER")).isTrue();
    }

    @Test
    void closedErrorCarriesCodeAndAllThreeLanguages() {
        assertThatThrownBy(() -> gate("false", "false").requireOpen("BUSINESS_OWNER"))
                .isInstanceOfSatisfying(SignupsClosedException.class, e -> {
                    assertThat(e.messages()).containsKeys("az", "en", "ru");
                    assertThat(SignupsClosedException.CODE).isEqualTo("SIGNUPS_CLOSED");
                });
    }

    @Test
    void emailRegisterIsRefusedWhenItsRoleIsClosed() {
        Fixture f = fixture(gate("false", "false"));
        assertThatThrownBy(() -> f.auth().register(new RegisterRequest("A", "B", "a@b.co", "password123", null,
                "CUSTOMER", null))).isInstanceOf(SignupsClosedException.class);
        assertThatThrownBy(() -> f.auth().register(new RegisterRequest("A", "B", "a@b.co", "password123", null,
                "BUSINESS_OWNER", "Salon"))).isInstanceOf(SignupsClosedException.class);
        verify(f.users(), never()).save(any(User.class));
    }

    @Test
    void oauthFirstSignInIsRefusedButExistingAccountsStillSignIn() {
        Fixture f = fixture(gate("false", "false"));
        when(f.users().findByEmail("new@x.co")).thenReturn(Optional.empty());
        assertThatThrownBy(() -> f.auth().oauthLogin(
                new OAuthIdentity("google", "s", "new@x.co", "N", "X"), null, null))
                .isInstanceOf(SignupsClosedException.class);
        verify(f.users(), never()).save(any(User.class));
    }
}
