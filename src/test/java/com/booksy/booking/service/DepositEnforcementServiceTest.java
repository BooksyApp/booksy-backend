package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.repository.AppointmentRepository;
import com.booksy.notification.api.BookingNotification;
import com.booksy.notification.api.BookingNotificationApi;

/**
 * #302: the scheduled job that auto-cancels a booking whose required deposit was never
 * paid within the enforcement window — the no-show-protection half of the deposit feature.
 */
class DepositEnforcementServiceTest {

    private final AppointmentRepository repo = mock(AppointmentRepository.class);
    private final SimpMessagingTemplate messaging = mock(SimpMessagingTemplate.class);
    private final BookingNotificationApi notifications = mock(BookingNotificationApi.class);
    private final WaitlistService waitlist = mock(WaitlistService.class);
    private final DepositEnforcementService svc =
            new DepositEnforcementService(repo, messaging, notifications, waitlist);

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(svc, "depositWindowMinutes", 120);
        when(repo.save(any(Appointment.class))).thenAnswer(i -> i.getArgument(0));
    }

    private Appointment expired(Long id) {
        Appointment a = new Appointment();
        a.setId(id);
        a.setBusinessId(3);
        a.setStaffId(7);
        a.setServiceId(10);
        a.setClientEmail("cust@x.test");
        a.setClientName("Cust");
        a.setServiceName("Cut");
        a.setAppointmentDate(LocalDate.now().plusDays(2));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(11, 0));
        a.setStatus("CONFIRMED");
        a.setPaymentStatus("PENDING_DEPOSIT");
        a.setDepositAmount(new java.math.BigDecimal("5.00"));
        return a;
    }

    @Test
    void cancelsAnExpiredUnpaidDepositAndFreesTheSlotForTheWaitlist() {
        Appointment a = expired(1L);
        when(repo.findUnpaidDepositsExpiredBefore(any())).thenReturn(List.of(a));

        svc.cancelBookingsWithUnpaidDeposits();

        assertThat(a.getStatus()).isEqualTo("CANCELLED");
        verify(repo).save(a);
        verify(notifications).bookingCancelled(any(BookingNotification.class));
        verify(messaging, times(2)).convertAndSend(contains("/topic/appointments/"), any(Object.class));
        // A freed slot is exactly the signal a waitlisted client is waiting for.
        verify(waitlist).onSlotFreed(org.mockito.ArgumentMatchers.eq(3L), org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(a.getAppointmentDate()), any(), any());
    }

    @Test
    void noExpiredDepositsTouchesNothing() {
        when(repo.findUnpaidDepositsExpiredBefore(any())).thenReturn(List.of());

        svc.cancelBookingsWithUnpaidDeposits();

        verify(repo, never()).save(any());
        verify(notifications, never()).bookingCancelled(any());
        verify(waitlist, never()).onSlotFreed(any(Long.class), any(Long.class), any(), any(), any());
    }

    @Test
    void aFailureOnOneBookingDoesNotStopTheBatch() {
        Appointment bad = expired(1L);
        Appointment ok = expired(2L);
        when(repo.findUnpaidDepositsExpiredBefore(any())).thenReturn(List.of(bad, ok));
        org.mockito.Mockito.doThrow(new RuntimeException("db down"))
                .when(repo).save(bad);

        svc.cancelBookingsWithUnpaidDeposits();

        // The batch survives — the second booking is still cancelled, notified and the
        // slot handed to the waitlist. The failed save's cancellation never got that far
        // (the exception is swallowed), so the next run simply re-picks it.
        verify(repo).save(ok);
        assertThat(ok.getStatus()).isEqualTo("CANCELLED");
        verify(notifications).bookingCancelled(any(BookingNotification.class));
        verify(waitlist).onSlotFreed(org.mockito.ArgumentMatchers.eq(3L), org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(ok.getAppointmentDate()), any(), any());
    }

    @Test
    void aNotificationFailureNeverBreaksTheCancellation() {
        Appointment a = expired(1L);
        when(repo.findUnpaidDepositsExpiredBefore(any())).thenReturn(List.of(a));
        org.mockito.Mockito.doThrow(new RuntimeException("smtp down"))
                .when(notifications).bookingCancelled(any());

        svc.cancelBookingsWithUnpaidDeposits();

        assertThat(a.getStatus()).isEqualTo("CANCELLED");
        verify(repo).save(a);
        verify(waitlist).onSlotFreed(org.mockito.ArgumentMatchers.eq(3L), org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.eq(a.getAppointmentDate()), any(), any());
    }
}
