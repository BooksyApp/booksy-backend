package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.dto.RegisterRequest;
import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.platform.web.CodedStatusException;

/** One email and one phone number per user account: register, profile and staff conflicts. */
class UniqueIdentityTest {

    private UserRepository users;
    private AuthService svc;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        var blocklist = mock(com.booksy.platform.security.BlocklistGuard.class);
        var provisioning = mock(com.booksy.business.api.BusinessProvisioningApi.class);
        PasswordEncoder encoder = mock(PasswordEncoder.class);
        svc = new AuthService(users, mock(RefreshTokenRepository.class), mock(JwtService.class), encoder, blocklist,
                mock(com.booksy.platform.security.AccessTokenDenylist.class), provisioning);
        lenient().when(blocklist.isBlocked(any(), any())).thenReturn(false);
        lenient().when(encoder.encode(any())).thenReturn("hash");
    }

    private static RegisterRequest customer(String email, String phone) {
        return new RegisterRequest("Ali", "Aliyev", email, "password123", phone, "CUSTOMER", null, null);
    }

    @Test
    void registerWithCaseDifferentEmailIsRefusedGenerically() {
        when(users.existsByEmail("ali@example.com")).thenReturn(true);
        assertThatThrownBy(() -> svc.register(customer("  Ali@Example.COM ", null)))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).isEqualTo("Registration could not be completed");
                    assertThat(e).isNotInstanceOf(CodedStatusException.class);   // no enumeration oracle
                });
        verify(users, never()).save(any());
    }

    @Test
    void registerWithDifferentlyFormattedPhoneIsRefusedWithTheSameGenericError() {
        when(users.existsByPhone("+994501234567")).thenReturn(true);
        assertThatThrownBy(() -> svc.register(customer("new@example.com", "050 123-45-67")))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getReason()).isEqualTo("Registration could not be completed");
                });
        verify(users, never()).save(any());
    }

    @Test
    void registerStoresTheNormalizedPhone() {
        when(users.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId(5L);
            return u;
        });
        try {
            svc.register(customer("New@Example.com", "0551112233"));
        } catch (RuntimeException ignored) {
            // token building is not under test
        }
        var captor = org.mockito.ArgumentCaptor.forClass(User.class);
        verify(users, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
        assertThat(captor.getAllValues().get(0).getPhone()).isEqualTo("+994551112233");
        assertThat(captor.getAllValues().get(0).getEmail()).isEqualTo("new@example.com");
    }

    @Test
    void profilePhoneTakenByAnotherAccountIs409PhoneTaken() {
        User me = User.builder().id(1L).email("me@example.com").build();
        when(users.findByEmail("me@example.com")).thenReturn(Optional.of(me));
        when(users.existsByPhoneAndIdNot("+994701234567", 1L)).thenReturn(true);
        assertThatThrownBy(() -> svc.updateProfile("me@example.com", null, null, "070 123 45 67", null))
                .isInstanceOfSatisfying(CodedStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.getCode()).isEqualTo("PHONE_TAKEN");
                    assertThat(e.getReason()).isEqualTo("Bu telefon nömrəsi artıq başqa hesaba bağlıdır");
                });
    }

    @Test
    void profileKeepingYourOwnPhoneIsFine() {
        User me = User.builder().id(1L).email("me@example.com").build();
        when(users.findByEmail("me@example.com")).thenReturn(Optional.of(me));
        when(users.existsByPhoneAndIdNot("+994701234567", 1L)).thenReturn(false);
        when(users.saveAndFlush(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        svc.updateProfile("me@example.com", null, null, "+994 70 123 45 67", null);
        assertThat(me.getPhone()).isEqualTo("+994701234567");
    }

    @Test
    void createStaffAccountMapsATakenEmailToEmailTaken() {
        PasswordEncoder enc = mock(PasswordEncoder.class);
        StaffAccountApiImpl impl = new StaffAccountApiImpl(users, enc);
        when(users.existsByEmail("x@example.com")).thenReturn(true);
        assertThatThrownBy(() -> impl.createStaffAccount(" X@Example.com", "X", null, "password123", 1L))
                .isInstanceOfSatisfying(CodedStatusException.class, e -> assertThat(e.getCode()).isEqualTo("EMAIL_TAKEN"));
        verify(users, never()).saveAndFlush(any());
    }
}
