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
    void joinStoresTheTimeTheCustomerTriedToBook() {
        when(repo.save(any(WaitlistEntry.class))).thenAnswer(i -> i.getArgument(0));
        when(jdbc.query(org.mockito.ArgumentMatchers.contains("SELECT business_id FROM"),
                any(org.springframework.jdbc.core.ResultSetExtractor.class), any())).thenReturn(1L);

        WaitlistEntry saved = svc.join("cust@x.test", new WaitlistRequest(1L, null, 5L, "Cust", null,
                LocalDate.of(2026, 9, 21), null, java.time.LocalTime.of(10, 0), java.time.LocalTime.of(12, 0),
                java.time.LocalTime.of(10, 30)));

        assertThat(saved.getPreferredTime()).isEqualTo(java.time.LocalTime.of(10, 30));
        assertThat(saved.getPreferredStartTime()).isEqualTo(java.time.LocalTime.of(10, 0));
        assertThat(saved.getStaffId()).isNull(); // any master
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

    @Test
    void freedSlotMessagesOnlyTheFirstMatchingWaiterAndHighlightsAll() {
        LocalDate d = LocalDate.of(2026, 9, 21);
        WaitlistEntry first = entry(1L, null);
        WaitlistEntry second = entry(2L, null);
        WaitlistEntry otherMaster = entry(3L, 99L);
        when(repo.findByBusinessIdAndServiceIdAndPreferredDateAndStatusInOrderByCreatedAtAsc(
                eq(1L), eq(5L), eq(d), any())).thenReturn(List.of(first, second, otherMaster));

        svc.onSlotFreed(1L, 5L, d, 7L, java.time.LocalTime.of(14, 0));

        verify(notifications, org.mockito.Mockito.times(1)).waitlistSlotOpened(any(WaitlistNotification.class));
        assertThat(first.getStatus()).isEqualTo("NOTIFIED");
        assertThat(first.getHoldUntil()).isNotNull();
        assertThat(second.getStatus()).isEqualTo("WAITING");
        assertThat(second.getSlotFreedAt()).isNotNull();   // highlighted, not messaged
        assertThat(otherMaster.getSlotFreedAt()).isNull(); // wants a different master
        // The first waiter's slot is really held (public availability reads slot_holds), once.
        verify(jdbc, org.mockito.Mockito.times(1)).update(contains("INSERT INTO slot_holds"),
                any(), any(), any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void autoNotifyOffStillHighlightsButSendsNothing() {
        LocalDate d = LocalDate.of(2026, 9, 21);
        WaitlistEntry e = entry(1L, null);
        e.setAutoNotify(false);
        when(repo.findByBusinessIdAndServiceIdAndPreferredDateAndStatusInOrderByCreatedAtAsc(
                eq(1L), eq(5L), eq(d), any())).thenReturn(List.of(e));

        svc.onSlotFreed(1L, 5L, d, 7L, java.time.LocalTime.of(14, 0));

        verify(notifications, never()).waitlistSlotOpened(any());
        verify(jdbc, never()).update(contains("INSERT INTO slot_holds"),
                any(), any(), any(), any(), any(), any(), any(), any(), any());
        assertThat(e.getSlotFreedAt()).isNotNull();
        assertThat(e.getStatus()).isEqualTo("WAITING");
    }

    @Test
    void timeWindowExcludesSlotsOutsideIt() {
        WaitlistEntry e = entry(1L, null);
        e.setPreferredStartTime(java.time.LocalTime.of(10, 0));
        e.setPreferredEndTime(java.time.LocalTime.of(12, 0));
        assertThat(WaitlistService.matches(e, 7L, java.time.LocalTime.of(11, 0))).isTrue();
        assertThat(WaitlistService.matches(e, 7L, java.time.LocalTime.of(14, 0))).isFalse();
    }

    private static WaitlistEntry entry(Long id, Long staffId) {
        WaitlistEntry e = new WaitlistEntry();
        e.setId(id);
        e.setStaffId(staffId);
        e.setClientEmail("c" + id + "@x.test");
        e.setClientName("C" + id);
        e.setPreferredDate(LocalDate.of(2026, 9, 21));
        return e;
    }

    @Test
    void timeOfDayPreferenceFiltersFreedSlots() {
        WaitlistEntry e = new WaitlistEntry();
        e.setTimeOfDay("MORNING,EVENING");
        assertThat(WaitlistService.matches(e, null, java.time.LocalTime.of(9, 0))).isTrue();
        assertThat(WaitlistService.matches(e, null, java.time.LocalTime.of(14, 0))).isFalse();
        assertThat(WaitlistService.matches(e, null, java.time.LocalTime.of(18, 30))).isTrue();
    }

    @Test
    void rangeEntryIsOfferedAFreedSlotInsideItsDates() {
        WaitlistEntry e = new WaitlistEntry();
        e.setId(9L);
        e.setBusinessId(1L);
        e.setServiceId(5L);
        e.setClientEmail("w@x.test");
        e.setStatus("WAITING");
        e.setPreferredDate(LocalDate.of(2026, 11, 20));
        e.setPreferredEndDate(LocalDate.of(2026, 11, 25));
        when(repo.findRangeCandidates(eq(1L), eq(5L), eq(LocalDate.of(2026, 11, 22)), any())).thenReturn(List.of(e));

        svc.onSlotFreed(1L, 5L, LocalDate.of(2026, 11, 22), 7L, java.time.LocalTime.of(10, 0));

        assertThat(e.getStatus()).isEqualTo("NOTIFIED");
        assertThat(e.getFreedDate()).isEqualTo(LocalDate.of(2026, 11, 22));
        assertThat(WaitlistService.isClaimable(e, java.time.LocalDateTime.now())).isTrue();
        verify(notifications).waitlistSlotOpened(org.mockito.ArgumentMatchers.argThat(
                (WaitlistNotification n) -> WaitlistNotification.OFFER.equals(n.kind())));
    }

    @Test
    void anOfferThatLapsedIsNotMadeToTheSamePersonForTheSameSlot() {
        WaitlistEntry e = new WaitlistEntry();
        e.setId(9L);
        e.setStatus("WAITING");
        e.setPreferredDate(LocalDate.of(2026, 11, 22));
        e.setLastOfferKey(WaitlistService.offerKey(7L, LocalDate.of(2026, 11, 22), java.time.LocalTime.of(10, 0)));
        when(repo.findByBusinessIdAndServiceIdAndPreferredDateAndStatusInOrderByCreatedAtAsc(
                eq(1L), eq(5L), eq(LocalDate.of(2026, 11, 22)), any())).thenReturn(List.of(e));

        svc.onSlotFreed(1L, 5L, LocalDate.of(2026, 11, 22), 7L, java.time.LocalTime.of(10, 0));

        assertThat(e.getStatus()).isEqualTo("WAITING");
        verify(notifications, never()).waitlistSlotOpened(any());
    }
}
