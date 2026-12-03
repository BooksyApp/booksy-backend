package com.booksy.staff.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.booksy.staff.dto.StaffCreateRequest;
import com.booksy.staff.dto.StaffDto;
import com.booksy.staff.model.Staff;
import com.booksy.staff.model.StaffWorkingHours;
import com.booksy.staff.repository.StaffRepository;
import com.booksy.staff.repository.StaffWorkingHoursRepository;

/**
 * #13 (salon-hub): update() used to unconditionally overwrite email/phone/position
 * with whatever the request carried (null if simply omitted) and unconditionally
 * delete-then-replace working hours regardless of whether a schedule was provided —
 * so a caller updating just one field silently wiped everything else. Confirmed live:
 * salon-hub's staff detail page saved only a (mislabeled) schedule field and ended up
 * erasing a real staff member's email, phone, position, and all working hours.
 */
class StaffServiceTest {

    private StaffRepository staffRepo;
    private StaffWorkingHoursRepository hoursRepo;
    private StaffService svc;
    private StaffInviteService invites;

    @BeforeEach
    void setUp() {
        staffRepo = mock(StaffRepository.class);
        hoursRepo = mock(StaffWorkingHoursRepository.class);
        svc = new StaffService(staffRepo, hoursRepo, mock(com.booksy.booking.api.StaffAppointmentsApi.class), invites = mock(StaffInviteService.class));

        lenient().when(staffRepo.save(any())).thenAnswer(i -> i.getArgument(0));
        lenient().when(hoursRepo.saveAll(any()))
                .thenAnswer(i -> new java.util.ArrayList<>((java.util.Collection<?>) i.getArgument(0)));
    }

    private Staff existingStaff() {
        return Staff.builder()
                .id(1L).businessId(3L).name("Aylin Qasimova")
                .email("aylin@x.test").phone("501112233").position("Hair Stylist")
                .isActive(true).role("STAFF")
                .build();
    }

    @Test
    void createLinksTheOwnersOwnStaffRowToTheirAccount() { // LR-03 "Only me"
        when(staffRepo.save(any())).thenAnswer(i -> {
            Staff st = i.getArgument(0);
            st.setId(42L);
            return st;
        });
        svc.create(new StaffCreateRequest(3L, "Owner", "owner@x.test", null, null, null, null, false, null, null));
        verify(invites).linkOwnerIfSelf(42L);
    }

    @Test
    void theOwnerAddingThemselvesWithInviteIsLinkedNotInvited() { // review R-1
        when(staffRepo.save(any())).thenAnswer(i -> {
            Staff st = i.getArgument(0);
            st.setId(43L);
            return st;
        });
        when(invites.linkOwnerIfSelf(43L)).thenReturn(true);
        svc.create(new StaffCreateRequest(3L, "Owner", "owner@x.test", null, null, null, null, true, null, null));
        verify(invites, never()).invite(anyLong(), any());
    }

    @Test
    void createWithoutEmailIsRejectedWithACode() { // founder rule: no silent team members
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                svc.create(new StaffCreateRequest(3L, "Aysel", " ", null, null, null, null, null, null, null), 7L))
                .isInstanceOf(com.booksy.platform.web.CodedStatusException.class)
                .satisfies(e -> assertThat(((com.booksy.platform.web.CodedStatusException) e).getCode())
                        .isEqualTo("STAFF_EMAIL_REQUIRED"));
        verify(staffRepo, never()).save(any());
    }

    @Test
    void createWithEmailAlwaysInvitesEvenWithoutTheOldToggle() {
        when(staffRepo.save(any())).thenAnswer(i -> {
            Staff st = i.getArgument(0);
            st.setId(44L);
            return st;
        });
        when(invites.invite(44L, null)).thenReturn(Map.of("status", "SENT", "expiresAt", "2026-12-08T10:00"));
        StaffDto d = svc.create(new StaffCreateRequest(3L, "Aysel", "aysel@x.test", null, null, null, null, false, null, null));
        verify(invites).invite(44L, null);
        assertThat(d.inviteStatus()).isEqualTo("SENT");
    }

    @Test
    void updateOmittingEveryOptionalFieldChangesNothing() {
        when(staffRepo.findById(1L)).thenReturn(Optional.of(existingStaff()));
        when(hoursRepo.findByStaffId(1L)).thenReturn(
                List.of(StaffWorkingHours.builder().staffId(1L).dayOfWeek("MONDAY")
                        .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(17, 0)).isWorking(true).build()));

        StaffCreateRequest request = new StaffCreateRequest(null, null, null, null, null, null, null, null, null, null);
        StaffDto result = svc.update(1L, request);

        assertThat(result.email()).isEqualTo("aylin@x.test");
        assertThat(result.phone()).isEqualTo("501112233");
        assertThat(result.name()).isEqualTo("Aylin Qasimova");
        // No schedule in the request — existing hours must be left alone, not deleted.
        verify(hoursRepo, never()).deleteByStaffId(anyLong());
        verify(hoursRepo, never()).saveAll(any());
    }

    @Test
    void updateWithOnlyScheduleDoesNotTouchContactFields() {
        when(staffRepo.findById(1L)).thenReturn(Optional.of(existingStaff()));

        StaffCreateRequest request = new StaffCreateRequest(
                null, null, null, null, null, null,
                Map.of("TUESDAY", new String[]{"10:00", "18:00"}), null, null, null);
        StaffDto result = svc.update(1L, request);

        assertThat(result.email()).isEqualTo("aylin@x.test");
        assertThat(result.phone()).isEqualTo("501112233");
        assertThat(result.position()).isEqualTo("Hair Stylist");
        verify(hoursRepo).deleteByStaffId(1L);
        verify(hoursRepo).saveAll(any());
    }

    @Test
    void updateWithExplicitEmptyScheduleClearsHours() {
        when(staffRepo.findById(1L)).thenReturn(Optional.of(existingStaff()));

        StaffCreateRequest request = new StaffCreateRequest(
                null, null, null, null, null, null, Map.of(), null, null, null);
        StaffDto result = svc.update(1L, request);

        verify(hoursRepo).deleteByStaffId(1L);
        assertThat(result.workingHoursStart()).isNullOrEmpty();
    }

    @Test
    void updateWithProvidedFieldsOverwritesThem() {
        when(staffRepo.findById(1L)).thenReturn(Optional.of(existingStaff()));

        StaffCreateRequest request = new StaffCreateRequest(
                null, null, "new@x.test", "509998877", "Colorist", null, null, null, null, null);
        StaffDto result = svc.update(1L, request);

        assertThat(result.email()).isEqualTo("new@x.test");
        assertThat(result.phone()).isEqualTo("509998877");
        assertThat(result.position()).isEqualTo("Colorist");
    }
}
