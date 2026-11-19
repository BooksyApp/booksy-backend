package com.booksy.booking.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import com.booksy.booking.model.Appointment;
import com.booksy.booking.service.BookingAppointmentService;
import com.booksy.booking.service.CancellationFeeService;
import com.booksy.business.api.BusinessPolicyApi;

/**
 * FG-W6-02: the salon's own actions use the same fee function as a customer cancellation -
 * a no-show always, a salon cancellation only when "charge fee" is ticked.
 */
class SalonFeeCollectionTest {

    private static final String REF = "22222222-2222-2222-2222-222222222222";
    private BookingAppointmentService appts;
    private BusinessPolicyApi policy;
    private CancellationFeeService fees;
    private BookingController controller;

    @BeforeEach
    void setUp() throws Exception {
        appts = mock(BookingAppointmentService.class);
        policy = mock(BusinessPolicyApi.class);
        fees = mock(CancellationFeeService.class);
        com.booksy.booking.api.BookingRefs refs = mock(com.booksy.booking.api.BookingRefs.class);
        when(refs.resolve(REF)).thenReturn(7L);
        controller = new BookingController(mock(SimpMessagingTemplate.class),
                mock(com.booksy.notification.api.BookingNotificationApi.class),
                mock(org.springframework.jdbc.core.JdbcTemplate.class),
                mock(com.booksy.booking.service.WaitlistService.class), refs,
                mock(com.booksy.booking.service.BookingScheduleValidator.class),
                mock(com.booksy.booking.service.BusinessClientDirectory.class), appts, policy,
                new com.booksy.booking.service.BookingOverridePolicy(),
                mock(com.booksy.platform.audit.AuditLogService.class));
        var f = BookingController.class.getDeclaredField("cancellationFees");
        f.setAccessible(true);
        f.set(controller, fees);

        Appointment a = new Appointment();
        a.setId(7L);
        a.setBusinessId(1L);
        a.setStatus("CONFIRMED");
        a.setClientEmail("c@x.test");
        a.setAppointmentDate(LocalDate.now().minusDays(1));
        a.setStartTime(LocalTime.of(10, 0));
        a.setEndTime(LocalTime.of(11, 0));
        when(appts.findById(7L)).thenReturn(a);
        when(appts.contactDetails(7L)).thenReturn(new String[] {"c@x.test", null});
        when(policy.cancellationFee(anyLong(), anyLong())).thenReturn(new BigDecimal("25"));
    }

    @Test
    void aNoShowCollectsTheFeeThroughTheSharedFunction() {
        controller.markNoShow(REF);

        verify(fees).settle(eq(7L), eq("c@x.test"), eq(new BigDecimal("25")));
    }

    @Test
    void aNoShowWithNoPolicyChargesNothing() {
        when(policy.cancellationFee(anyLong(), anyLong())).thenReturn(BigDecimal.ZERO);

        controller.markNoShow(REF);

        verify(fees, never()).settle(anyLong(), any(), any());
    }

    @Test
    void aSalonCancellationChargesOnlyWhenTheBoxIsTicked() {
        controller.cancelBooking(REF, Map.of("note", "sorry"));
        verify(fees, never()).settle(anyLong(), any(), any());

        // The first call flipped the shared object; reset it for the ticked run.
        Appointment again = new Appointment();
        again.setId(7L);
        again.setBusinessId(1L);
        again.setStatus("CONFIRMED");
        again.setClientEmail("c@x.test");
        again.setAppointmentDate(LocalDate.now().plusDays(1));
        again.setStartTime(LocalTime.of(10, 0));
        again.setEndTime(LocalTime.of(11, 0));
        when(appts.findById(7L)).thenReturn(again);

        controller.cancelBooking(REF, Map.of("chargeFee", true));

        verify(fees).settle(eq(7L), eq("c@x.test"), eq(new BigDecimal("25")));
    }
}
