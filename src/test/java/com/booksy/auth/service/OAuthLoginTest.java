package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;

import com.booksy.auth.controller.AuthController;
import com.booksy.auth.dto.AuthResponse;
import com.booksy.auth.dto.OAuthRequest;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.platform.security.AccessTokenDenylist;
import com.booksy.platform.security.BlocklistGuard;

class OAuthLoginTest {

    @Test
    void createsCustomerOnceThenLogsInAgain() {
        UserRepository users = mock(UserRepository.class);
        RefreshTokenRepository refresh = mock(RefreshTokenRepository.class);
        JwtService jwt = mock(JwtService.class);
        PasswordEncoder enc = mock(PasswordEncoder.class);
        BlocklistGuard blocklist = mock(BlocklistGuard.class);
        AuthService auth = new AuthService(users, refresh, jwt, enc, blocklist,
                mock(AccessTokenDenylist.class), mock(com.booksy.business.api.BusinessProvisioningApi.class));
        when(enc.encode(any())).thenReturn("hash");
        when(jwt.generateAccessToken(any(), any(), any(), any())).thenReturn("access");
        when(jwt.generateRefreshTokenValue()).thenReturn("refresh");
        when(jwt.getRefreshExpirationMs()).thenReturn(3_600_000L);

        List<User> db = new ArrayList<>();
        when(users.findByEmail(any())).thenAnswer(i -> db.stream().filter(u -> u.getEmail().equals(i.getArgument(0))).findFirst());
        when(users.save(any(User.class))).thenAnswer(i -> {
            User u = i.getArgument(0);
            if (u.getId() == null) { u.setId(42L); db.add(u); }
            return u;
        });

        OAuthTokenVerifier verifier = mock(OAuthTokenVerifier.class);
        when(verifier.isConfigured("google")).thenReturn(true);
        when(verifier.verify("google", "tok")).thenReturn(
                new OAuthIdentity("google", "sub", "jane@example.com", "Jane", "Doe"));
        AuthController c = new AuthController(auth, null, null, verifier);

        var first = c.oauth("google", new OAuthRequest("tok", null, null));
        var second = c.oauth("google", new OAuthRequest("tok", null, null));

        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        AuthResponse body = first.getBody();
        assertThat(body.accessToken()).isEqualTo("access");
        assertThat(db).hasSize(1);
        User u = db.get(0);
        assertThat(u.getRole()).isEqualTo("CUSTOMER");
        assertThat(u.getEmailVerified()).isTrue();
        assertThat(u.getOauthProvider()).isEqualTo("google");
        assertThat(second.getBody().userId()).isEqualTo(42L);
    }

    @Test
    void unconfiguredProviderAnswers404() {
        OAuthTokenVerifier verifier = mock(OAuthTokenVerifier.class);
        AuthController c = new AuthController(null, null, null, verifier);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> c.oauth("google", new OAuthRequest("t", null, null)))
                .isInstanceOfSatisfying(org.springframework.web.server.ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode().value()).isEqualTo(404));
    }
}
