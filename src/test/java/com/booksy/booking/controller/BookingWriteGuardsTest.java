package com.booksy.booking.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.web.server.ResponseStatusException;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingAppointmentService;
import com.booksy.booking.service.BookingAppointmentService.ServiceSnapshot;
import com.booksy.booking.service.BookingScheduleValidator;
import com.booksy.booking.service.BusinessClientDirectory;
import com.booksy.notification.api.BookingNotificationApi;

/** #251/#254/#256/#273: write-path guards on BookingController. */
class BookingWriteGuardsTest {

    private BookingAppointmentService appts;
    private BookingController controller;
    private BookingNotificationApi notifications;
    private com.booksy.booking.api.BookingRefs refs;
    private static final String PUBLIC_7 = "11111111-1111-1111-1111-111111111111";

    @BeforeEach
    void setUp() {
        appts = mock(BookingAppointmentService.class);
        refs = mock(com.booksy.booking.api.BookingRefs.class);
        when(refs.resolve(PUBLIC_7)).thenReturn(7L);
        notifications = mock(BookingNotificationApi.class);
        controller = new BookingController(mock(SimpMessagingTemplate.class), notifications,
                mock(org.springframework.jdbc.core.JdbcTemplate.class),
                mock(com.booksy.booking.service.WaitlistService.class), refs,
                mock(BookingScheduleValidator.class), mock(BusinessClientDirectory.class), appts,
                mock(com.booksy.business.api.BusinessPolicyApi.class),
                new com.booksy.booking.service.BookingOverridePolicy(),
                mock(com.booksy.platform.audit.AuditLogService.class));
    }

    private static BookingController.BookingRequest req(int businessId, int serviceId) {
        return req(businessId, serviceId, null);
    }

    private static BookingController.BookingRequest req(int businessId, int serviceId, java.util.UUID visitId) {
        return new BookingController.BookingRequest(businessId, 0, null, serviceId,
                LocalDate.now().plusDays(2), LocalTime.of(10, 0), LocalTime.of(11, 0),
                "A", null, null, null, null, null, null, null, visitId, null, null);
    }

    @Test
    void aVisitsEarlierServicesHoldTheConfirmationAndTheLastSendsIt() { // H-01
        java.util.UUID visit = java.util.UUID.randomUUID();
        when(appts.serviceSnapshot(anyLong(), anyLong()))
                .thenReturn(new ServiceSnapshot("Cut", java.math.BigDecimal.TEN));
        BookingController.BookingRequest first = new BookingController.BookingRequest(1, 0, null, 5,
                LocalDate.now().plusDays(2), LocalTime.of(10, 0), LocalTime.of(11, 0),
                "A", null, "a@x.test", null, null, null, null, null, visit, true, null);
        controller.createBooking(first, null, null);
        verify(notifications, org.mockito.Mockito.never()).bookingConfirmed(any());
        controller.createBooking(req(1, 5, visit), null, null);
        verify(notifications).bookingConfirmed(any());
    }

    @Test
    void createStampsTheVisitIdSoHubServicesGroupIntoOneVisit() { // H-01
        java.util.UUID visit = java.util.UUID.randomUUID();
        when(appts.serviceSnapshot(anyLong(), anyLong()))
                .thenReturn(new ServiceSnapshot("Cut", java.math.BigDecimal.TEN));
        when(appts.visitBelongsElsewhere(visit, 1L, null, null, null, null)).thenReturn(false);
        Appointment created = controller.createBooking(req(1, 5, visit), null, null);
        ArgumentCaptor<Appointment> saved = ArgumentCaptor.forClass(Appointment.class);
        verify(appts).insertIfSlotFree(saved.capture(), any(), any(), any());
        assertThat(saved.getValue().getVisitId()).isEqualTo(visit);
        assertThat(created.getVisitId()).isEqualTo(visit);
    }

    @Test
    void createWithoutVisitIdStaysAStandaloneBooking() { // H-01
        when(appts.serviceSnapshot(anyLong(), anyLong()))
                .thenReturn(new ServiceSnapshot("Cut", java.math.BigDecimal.TEN));
        Appointment created = controller.createBooking(req(1, 5), null, null);
        assertThat(created.getVisitId()).isNull();
    }

    @Test
    void createRejectsAVisitIdOfAnotherSalon() { // H-01: no cross-tenant visit splicing
        java.util.UUID foreign = java.util.UUID.randomUUID();
        when(appts.serviceSnapshot(anyLong(), anyLong()))
                .thenReturn(new ServiceSnapshot("Cut", java.math.BigDecimal.TEN));
        when(appts.visitBelongsElsewhere(foreign, 1L, null, null, "A", null)).thenReturn(true);
        assertThatThrownBy(() -> controller.createBooking(req(1, 5, foreign), null, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("400");
        verify(appts, org.mockito.Mockito.never()).insertIfSlotFree(any(), any(), any(), any());
    }

    private static Appointment appt(long id, long businessId, long serviceId) {
        Appointment a = new Appointment();
        a.setId(id);
        a.setBusinessId(businessId);
        a.setServiceId(serviceId);
        a.setStatus("CONFIRMED");
        a.setAppointmentDate(LocalDate.now().plusDays(2));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(11, 0));
        return a;
    }

    @Test
    void createRejectsUnknownOrInactiveService() {
        when(appts.serviceSnapshot(anyLong(), anyLong())).thenReturn(null); // #251/#273
        assertThatThrownBy(() -> controller.createBooking(req(1, 999), null, null))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("422")
                .hasMessageContaining("service 999");
    }

    @Test
    void updateIgnoresBodyBusinessIdAndKeepsTheExistingTenant() {
        when(appts.findById(7L)).thenReturn(appt(7, 1, 5));
        when(appts.serviceSnapshot(anyLong(), anyLong())).thenReturn(new ServiceSnapshot("Cut", null));

        controller.updateBooking(PUBLIC_7, req(999, 5), null, null); // body says business 999

        ArgumentCaptor<Appointment> saved = ArgumentCaptor.forClass(Appointment.class);
        verify(appts).updateIfSlotFree(eqLong(7L), saved.capture(), any(), any());
        assertThat(saved.getValue().getBusinessId()).isEqualTo(1L); // #256: not 999
    }

    @Test
    void deleteIsASoftCancelNotAHardDelete() {
        when(appts.findById(7L)).thenReturn(appt(7, 1, 5));
        controller.deleteBooking(PUBLIC_7);
        verify(appts).cancelById(7L); // #254
    }

    private static long eqLong(long v) {
        return org.mockito.ArgumentMatchers.eq(v);
    }
}
