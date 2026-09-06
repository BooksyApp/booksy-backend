package com.booksy.staff.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.booksy.booking.api.StaffAppointmentsApi;
import com.booksy.staff.model.Staff;
import com.booksy.staff.repository.StaffRepository;
import com.booksy.staff.repository.StaffWorkingHoursRepository;

/** #198: deactivating a staff member cancels their future appointments in-process. */
class StaffDeactivateTest {

    private StaffRepository staffRepo;
    private StaffAppointmentsApi bookingAppointments;
    private StaffService svc;

    @BeforeEach
    void setUp() {
        staffRepo = mock(StaffRepository.class);
        bookingAppointments = mock(StaffAppointmentsApi.class);
        svc = new StaffService(staffRepo, mock(StaffWorkingHoursRepository.class), bookingAppointments, mock(com.booksy.invitation.api.InvitationApi.class));
    }

    @Test
    void deactivateSoftDeletesAndCancelsFutureAppointments() {
        Staff s = Staff.builder().id(5L).businessId(9L).name("Alex").isActive(true).build();
        when(staffRepo.findById(5L)).thenReturn(Optional.of(s));

        svc.deactivate(5L);

        verify(staffRepo).save(org.mockito.ArgumentMatchers.argThat(saved -> Boolean.FALSE.equals(saved.getIsActive())));
        verify(bookingAppointments).cancelFutureAppointmentsForStaff(9L, 5L);
    }
}
