package com.booksy.auth.service;

import com.booksy.auth.dto.LoginRequest;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #86: config-gated "email must be verified" login check.
 * #117: nightly purge of expired refresh tokens.
 */
class AuthServiceTest {

    private UserRepository users;
    private RefreshTokenRepository refreshTokens;
    private JwtService jwt;
    private PasswordEncoder encoder;
    private AuthService svc;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        refreshTokens = mock(RefreshTokenRepository.class);
        jwt = mock(JwtService.class);
        encoder = mock(PasswordEncoder.class);
        svc = new AuthService(users, refreshTokens, jwt, encoder);

        lenient().when(encoder.matches(any(), any())).thenReturn(true);
        lenient().when(jwt.generateAccessToken(any(), any(), any(), any())).thenReturn("access");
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
    @DisplayName("#117: the purge job deletes refresh tokens past their expiry")
    void purgeDeletesExpired() {
        svc.purgeExpiredRefreshTokens();

        verify(refreshTokens).deleteByExpiresAtBefore(any(LocalDateTime.class));
    }
}
