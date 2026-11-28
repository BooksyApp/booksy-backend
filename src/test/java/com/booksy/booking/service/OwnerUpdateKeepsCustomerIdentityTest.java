package com.booksy.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalDate;
import java.time.LocalTime;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

import com.booksy.booking.model.Appointment;

/** B-03: an owner reschedule/edit that does not send the customer's identity must not wipe it. */
class OwnerUpdateKeepsCustomerIdentityTest {

    @Test
    void updateKeepsStoredIdentityWhenTheRequestOmitsIt() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(anyString(), org.mockito.ArgumentMatchers.any(Object[].class))).thenReturn(1);
        BookingAppointmentService svc = new BookingAppointmentService(jdbc,
                new com.booksy.platform.audit.AuditLogService(jdbc), new ConsentFormService(jdbc, null));
        Appointment a = new Appointment();
        a.setBusinessId(1);
        a.setStaffId(3);
        a.setServiceId(2);
        a.setAppointmentDate(LocalDate.of(2026, 12, 1));
        a.setStartTime(LocalTime.of(12, 0));
        a.setEndTime(LocalTime.of(13, 0));
        a.setStatus("CONFIRMED");
        svc.updateIfSlotFree(9L, a, new BookingAppointmentService.BookingRequestValues(
                null, a.getStartTime(), a.getEndTime(), null, null, null, null, null, null));
        ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(sql.capture(), org.mockito.ArgumentMatchers.any(Object[].class));
        assertThat(sql.getValue())
                .contains("client_email = COALESCE(NULLIF(?, ''), client_email)")
                .contains("client_phone = COALESCE(NULLIF(?, ''), client_phone)")
                .contains("client_name = COALESCE(NULLIF(?, ''), client_name)")
                .contains("client_id = COALESCE(CAST(? AS bigint), client_id)");
    }
}
