package com.booksy.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.auth.model.User;
import com.booksy.auth.repository.RefreshTokenRepository;
import com.booksy.auth.repository.UserRepository;
import com.booksy.booking.api.PlatformBookingApi;
import com.booksy.business.api.BusinessClosureApi;
import com.booksy.staff.api.TeamLoginApi;
import com.booksy.subscription.api.SalonSubscriptionApi;

/** Apple 5.1.1(v): every role can close its account from the app; an owner's salon closes with it. */
class AccountDeletionServiceTest {

    private final UserRepository users = mock(UserRepository.class);
    private final RefreshTokenRepository refreshTokens = mock(RefreshTokenRepository.class);
    private final PasswordEncoder encoder = mock(PasswordEncoder.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BusinessClosureApi businesses = mock(BusinessClosureApi.class);
    private final PlatformBookingApi bookings = mock(PlatformBookingApi.class);
    private final TeamLoginApi teamLogins = mock(TeamLoginApi.class);
    private final SalonSubscriptionApi subscriptions = mock(SalonSubscriptionApi.class);
    private final AccountDeletionService service = new AccountDeletionService(
            users, refreshTokens, encoder, jdbc, businesses, bookings, teamLogins, subscriptions);

    private User user(long id, String email, String role) {
        User u = new User();
        u.setId(id);
        u.setEmail(email);
        u.setRole(role);
        u.setFirstName("Aysel");
        u.setLastName("Quliyeva");
        u.setPhone("+994500000000");
        u.setPasswordHash("hash");
        when(users.findByEmail(email)).thenReturn(Optional.of(u));
        when(encoder.matches("right", "hash")).thenReturn(true);
        when(encoder.encode(anyString())).thenReturn("unusable");
        return u;
    }

    private static void assertAnonymised(User u) {
        assertThat(u.getEmail()).startsWith("deleted+").endsWith("@booqi.invalid");
        assertThat(u.getFirstName()).isEqualTo("Deleted");
        assertThat(u.getPhone()).isNull();
        assertThat(u.getIsActive()).isFalse();
        assertThat(u.getDeletedAt()).isNotNull();
        assertThat(u.getPasswordHash()).isEqualTo("unusable");
    }

    @Test
    void customerWithNoSalonIsAnonymisedAndTouchesNoSalon() {
        User u = user(1L, "c@example.com", "CUSTOMER");
        when(businesses.ownedBy(1L)).thenReturn(List.of());

        AccountDeletionService.Result r = service.deleteAccount("c@example.com", "right");

        assertThat(r).isEqualTo(new AccountDeletionService.Result(true, 0, 0, null));
        assertAnonymised(u);
        verify(jdbc).update("DELETE FROM device_tokens WHERE owner_email = ?", "c@example.com");
        verify(refreshTokens).deleteByUserId(1L);
        verify(businesses, never()).closeByOwner(anyLong(), anyString());
        verifyNoInteractions(bookings, subscriptions);
    }

    /** MULTI-ROLE regression 8: the role label is CUSTOMER but the account owns a salon and sits on a team. */
    @Test
    void customerBornOwnerAndStaffClosesSalonsUnlinksSeatsAndAnonymisesOnce() {
        User u = user(7L, "dual@example.com", "CUSTOMER");
        when(businesses.ownedBy(7L)).thenReturn(List.of(new BusinessClosureApi.OwnedBusiness(20L, "Mine")));
        when(businesses.closeByOwner(20L, AccountDeletionService.CLOSED_REASON)).thenReturn(true);
        when(bookings.cancelUpcomingForClosedSalon(20L, AccountDeletionService.CLOSED_REASON)).thenReturn(2);

        AccountDeletionService.Result r = service.deleteAccount("dual@example.com", "right");

        assertThat(r.businessesClosed()).isEqualTo(1);
        assertThat(r.appointmentsCancelled()).isEqualTo(2);
        verify(teamLogins).unlinkBusiness(20L);
        verify(teamLogins).unlinkUser(7L);
        assertAnonymised(u);
        verify(refreshTokens).deleteByUserId(7L);
    }

    @Test
    void teamMemberLosesTheLoginButTheStaffRowStays() {
        User u = user(2L, "s@example.com", "STAFF");
        when(businesses.ownedBy(2L)).thenReturn(List.of());

        AccountDeletionService.Result r = service.deleteAccount("s@example.com", "right");

        assertThat(r).isEqualTo(new AccountDeletionService.Result(true, 0, 0, null));
        assertAnonymised(u);
        verify(teamLogins).unlinkUser(2L);
        verify(teamLogins, never()).unlinkBusiness(anyLong());
        verify(bookings, never()).cancelUpcomingForClosedSalon(anyLong(), anyString());
        verify(refreshTokens).deleteByUserId(2L);
        verify(jdbc).update("DELETE FROM device_tokens WHERE owner_email = ?", "s@example.com");
    }

    @Test
    void ownerClosesEverySalonAndCancelsItsUpcomingBookings() {
        User u = user(3L, "o@example.com", "BUSINESS_OWNER");
        when(businesses.ownedBy(3L)).thenReturn(List.of(
                new BusinessClosureApi.OwnedBusiness(10L, "Salon A"),
                new BusinessClosureApi.OwnedBusiness(11L, "Salon B")));
        when(businesses.closeByOwner(anyLong(), anyString())).thenReturn(true);
        when(bookings.cancelUpcomingForClosedSalon(10L, AccountDeletionService.CLOSED_REASON)).thenReturn(4);
        when(bookings.cancelUpcomingForClosedSalon(11L, AccountDeletionService.CLOSED_REASON)).thenReturn(1);
        when(subscriptions.willStillCharge(10L)).thenReturn(true);

        AccountDeletionService.Result r = service.deleteAccount("o@example.com", "right");

        assertThat(r.deleted()).isTrue();
        assertThat(r.businessesClosed()).isEqualTo(2);
        assertThat(r.appointmentsCancelled()).isEqualTo(5);
        assertThat(r.billingNote()).isNotBlank();
        verify(businesses).closeByOwner(10L, "Salon fəaliyyətini dayandırdı");
        verify(businesses).closeByOwner(11L, "Salon fəaliyyətini dayandırdı");
        verify(teamLogins).unlinkBusiness(10L);
        verify(teamLogins).unlinkBusiness(11L);
        verify(teamLogins).unlinkUser(3L);
        assertAnonymised(u);
        verify(refreshTokens).deleteByUserId(3L);
        // No transaction in a unit test, so the audit row is written straight away; it names no person.
        verify(jdbc).update(anyString(), eq("owner-self-service"), eq("business.closed_by_owner"),
                eq("business"), eq("10"), eq("owner user 3; bookings cancelled 5; billing still active [10]"));
    }

    @Test
    void wrongPasswordChangesNothing() {
        User u = user(4L, "o2@example.com", "BUSINESS_OWNER");

        assertThatThrownBy(() -> service.deleteAccount("o2@example.com", "wrong"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("Password is incorrect");

        assertThat(u.getEmail()).isEqualTo("o2@example.com");
        assertThat(u.getDeletedAt()).isNull();
        verifyNoInteractions(businesses, bookings, teamLogins, subscriptions, refreshTokens);
        verify(users, never()).save(any());
    }

    @Test
    void secondCallIsANoOp() {
        User u = user(5L, "gone@example.com", "BUSINESS_OWNER");
        u.setDeletedAt(LocalDateTime.now().minusMinutes(1));

        AccountDeletionService.Result r = service.deleteAccount("gone@example.com", "anything");

        assertThat(r).isEqualTo(new AccountDeletionService.Result(true, 0, 0, null));
        verifyNoInteractions(businesses, bookings, teamLogins, subscriptions, refreshTokens, jdbc);
        verify(users, never()).save(any());
    }

    @Test
    void platformAdminIsRefused() {
        user(6L, "a@example.com", "ADMIN");
        assertThatThrownBy(() -> service.deleteAccount("a@example.com", "right"))
                .isInstanceOf(ResponseStatusException.class);
        verifyNoInteractions(businesses, bookings, teamLogins, refreshTokens);
    }
}
