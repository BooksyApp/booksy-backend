package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.dto.WaitlistRequest;
import com.booksy.booking.model.WaitlistEntry;
import com.booksy.booking.repository.WaitlistEntryRepository;
import com.booksy.notification.api.BookingNotificationApi;
import com.booksy.notification.api.WaitlistNotification;

/** #279: the waitlist — join, list, cancel, and the notify-on-cancellation hook. */
class WaitlistServiceTest {

    private final WaitlistEntryRepository repo = mock(WaitlistEntryRepository.class);
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BookingNotificationApi notifications = mock(BookingNotificationApi.class);
    private final WaitlistService svc = new WaitlistService(repo, jdbc, notifications);

    @Test
    void joinPersistsAWaitingEntry() {
        when(repo.save(any(WaitlistEntry.class))).thenAnswer(i -> i.getArgument(0));
        // Service 5 is salon 1's.
        when(jdbc.query(org.mockito.ArgumentMatchers.contains("SELECT business_id FROM services"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(1L);

        WaitlistEntry saved = svc.join("cust@x.test",
                new WaitlistRequest(1L, null, 5L, "Cust", null, LocalDate.of(2026, 9, 21), null));

        assertThat(saved.getStatus()).isEqualTo("WAITING");
        assertThat(saved.getClientEmail()).isEqualTo("cust@x.test");
        assertThat(saved.getServiceId()).isEqualTo(5L);
    }

    @Test
    void cancelSomeoneElsesEntryIs403() {
        WaitlistEntry entry = new WaitlistEntry();
        entry.setId(1L);
        entry.setClientEmail("owner@x.test");
        when(repo.findById(1L)).thenReturn(Optional.of(entry));

        assertThatThrownBy(() -> svc.cancel(1L, "someone-else@x.test"))
                .isInstanceOf(ResponseStatusException.class).hasMessageContaining("403");
    }

    @Test
    void cancelOwnEntrySetsCancelledStatus() {
        WaitlistEntry entry = new WaitlistEntry();
        entry.setId(1L);
        entry.setClientEmail("owner@x.test");
        entry.setStatus("WAITING");
        when(repo.findById(1L)).thenReturn(Optional.of(entry));

        svc.cancel(1L, "owner@x.test");

        assertThat(entry.getStatus()).isEqualTo("CANCELLED");
        verify(repo).save(entry);
    }

    @Test
    void notifyWaitingClientsNotifiesEachMatchAndMarksThemNotified() {
        WaitlistEntry a = new WaitlistEntry();
        a.setId(1L);
        a.setClientEmail("a@x.test");
        a.setClientName("A");
        a.setPreferredDate(LocalDate.of(2026, 9, 21));
        WaitlistEntry b = new WaitlistEntry();
        b.setId(2L);
        b.setClientEmail("b@x.test");
        b.setClientName("B");
        b.setPreferredDate(LocalDate.of(2026, 9, 21));
        when(repo.findByBusinessIdAndServiceIdAndPreferredDateAndStatus(1L, 5L, LocalDate.of(2026, 9, 21), "WAITING"))
                .thenReturn(List.of(a, b));
        when(jdbc.queryForMap(contains("FROM services"), eq(5L))).thenReturn(Map.of("name", "Cut"));
        when(jdbc.queryForMap(contains("FROM businesses"), eq(1L))).thenReturn(Map.of("name", "Salon"));

        svc.notifyWaitingClients(1L, 5L, LocalDate.of(2026, 9, 21));

        verify(notifications, times(2)).waitlistSlotOpened(any(WaitlistNotification.class));
        assertThat(a.getStatus()).isEqualTo("NOTIFIED");
        assertThat(b.getStatus()).isEqualTo("NOTIFIED");
    }

    @Test
    void noWaitingEntriesSendsNothing() {
        when(repo.findByBusinessIdAndServiceIdAndPreferredDateAndStatus(1L, 5L, LocalDate.of(2026, 9, 21), "WAITING"))
                .thenReturn(List.of());

        svc.notifyWaitingClients(1L, 5L, LocalDate.of(2026, 9, 21));

        verify(notifications, never()).waitlistSlotOpened(any());
    }

    @Test
    void aFailureLookingUpNamesStillNotifiesWithFallbackText() {
        WaitlistEntry a = new WaitlistEntry();
        a.setId(1L);
        a.setClientEmail("a@x.test");
        a.setClientName("A");
        a.setPreferredDate(LocalDate.of(2026, 9, 21));
        when(repo.findByBusinessIdAndServiceIdAndPreferredDateAndStatus(1L, 5L, LocalDate.of(2026, 9, 21), "WAITING"))
                .thenReturn(List.of(a));
        when(jdbc.queryForMap(contains("FROM services"), eq(5L))).thenThrow(new RuntimeException("db down"));
        when(jdbc.queryForMap(contains("FROM businesses"), eq(1L))).thenThrow(new RuntimeException("db down"));

        svc.notifyWaitingClients(1L, 5L, LocalDate.of(2026, 9, 21));

        verify(notifications).waitlistSlotOpened(any(WaitlistNotification.class));
        assertThat(a.getStatus()).isEqualTo("NOTIFIED");
    }

    @Test
    void joinRefusesAnotherSalonsService() {
        when(jdbc.query(org.mockito.ArgumentMatchers.contains("SELECT business_id FROM services"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any()))
                .thenReturn(3L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> svc.join("cust@x.test",
                new WaitlistRequest(1L, null, 5L, "Cust", null, LocalDate.of(2026, 9, 21), null)))
                .hasMessageContaining("422");
    }
}
