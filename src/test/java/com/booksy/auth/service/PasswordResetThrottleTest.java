package com.booksy.auth.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;

/** SEC-24: a reset link is mailed at most once a minute and five times an hour per account. */
class PasswordResetThrottleTest {

    private final UserRepository users = mock(UserRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final com.booksy.notification.api.PlatformMessageApi messages =
            mock(com.booksy.notification.api.PlatformMessageApi.class);
    private final PasswordResetService svc = new PasswordResetService(users, mock(RefreshTokenRepository.class),
            mock(PasswordEncoder.class), messages, jdbc);

    private void recent(int lastMinute, int lastHour) {
        User u = new User();
        u.setId(5L);
        u.setEmail("v@x.test");
        u.setIsActive(true);
        when(users.findByEmail("v@x.test")).thenReturn(Optional.of(u));
        when(jdbc.queryForMap(contains("FROM password_reset_tokens"), eq(5L)))
                .thenReturn(Map.of("last_minute", lastMinute, "last_hour", lastHour));
    }

    @Test
    void aSecondRequestWithinAMinuteSendsNothing() {
        recent(1, 1);
        svc.request("v@x.test");
        verify(messages, never()).sendPasswordReset(anyString(), anyString(), anyLong());
        verify(jdbc, never()).update(contains("INSERT INTO password_reset_tokens"), any(), any(), any());
    }

    @Test
    void theSixthRequestInAnHourSendsNothing() {
        recent(0, 5);
        svc.request("v@x.test");
        verify(messages, never()).sendPasswordReset(anyString(), anyString(), anyLong());
    }

    @Test
    void aFirstRequestIsSent() {
        recent(0, 0);
        svc.request("v@x.test");
        verify(messages).sendPasswordReset(eq("v@x.test"), anyString(), anyLong());
    }
}
